/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What asks before it moves on Home's Home Assistant card. Made-up entities, no network. */
class HaCardTapsTest {
  private val asks = ControlCenterConfig.Settings()
  private val kids = asks.copy(portalMode = ControlCenterConfig.MODE_KIDS)
  private val door = "cover.back"

  private fun state(id: String, raw: String, cls: String? = null, name: String = if (CcPolicy.plain(id)) "Lamp" else "Back door", members: List<String>? = null) =
      HaClient.parseState(JSONObject().put("entity_id", id).put("state", raw)
          .put("attributes", JSONObject().put("friendly_name", name).putOpt("device_class", cls)
              .putOpt("entity_id", members?.let { JSONArray(it) })))

  private fun scene(vararg members: String, name: String = "Movie") = state("scene.x", "unknown", name = name, members = members.toList())

  /** The card with one tile, its question and a server that notes what it gets. */
  private inner class Card(scope: CoroutineScope, var found: HaClient.EntityState?, var settings: ControlCenterConfig.Settings = asks,
      val car: CcTeslaIds = CcTeslaIds.NONE) :
      HaTileLink {
    val sent = mutableListOf<String>()
    private val jobs = mutableListOf<Job>()
    var reply: suspend () -> HaReply = { HaReply.DONE }
    var clock = 10_000L
    val said = mutableListOf<String>()
    val tiles: HaTileRunner = HaTileRunner(0, this, pause = { note() })
    /** What the engine, and Home Assistant itself, know beside the tile; [looked]: what was asked for at a tap. */
    val registry = mutableMapOf<String, CcEntity>()
    val house = mutableMapOf<String, HaClient.EntityState>()
    val looked = mutableListOf<List<String>>()
    var lookTakes: suspend () -> Unit = {}
    /** These are read before [lookTakes]. */
    var early = emptySet<String>()
    /** The wait before a tile says "Sending…"; without end unless a test sets it. */
    var sayingWaits: suspend (Long) -> Unit = { awaitCancellation() }
    val agreed = mutableListOf<HaDashboardSession.Action>()
    val doors = mutableSetOf<String>()
    private val scenes get() = agreed.filterIsInstance<HaDashboardSession.Action.Scene>()
    val taps = HaCardTaps(object : HaCardTaps.Port {
      override val truth get() = tiles.truth
      override fun rules() = HaDashboardGuard.Rules(settings, car = car,
          scenesSeen = (scenes.filter { it.members != null }.map { it.yes ?: it.id } +
              agreed.filterIsInstance<HaDashboardSession.Action.Tap>().mapNotNull { it.yes }).toSet().let { CcUnclear.without(it, doors) },
          approved = scenes.filter { it.members == null }.map { it.id }.toSet())
      override fun now() = clock
      override fun known(id: String) = registry[id]
      override suspend fun look(ids: List<String>, got: (List<HaClient.EntityState>) -> Unit) {
        looked += ids
        val (first, rest) = ids.partition { it in early }
        got(first.mapNotNull { house[it] })
        lookTakes()
        got(rest.mapNotNull { house[it] })
      }
      override fun start(work: suspend () -> Unit) = scope.launch(start = CoroutineStart.UNDISPATCHED) { work() }.also { jobs += it }
      override fun tap(id: String, to: HaAim?) { start { tiles.tap(id, to) } }
      override fun refuse(id: String, kids: Boolean) { start { tiles.refuse(id, kids) } }
      override fun agreed(action: HaDashboardSession.Action) { agreed += action }
      override fun doors(ids: Set<String>) { doors += ids }
    }, lookMs = LOOK_MS, pause = { sayingWaits(it) })

    /** The tile [said] is about, when it isn't the one the card has. */
    var watched: String? = null
    private fun note() { said += status() }
    fun status(id: String = watched ?: found?.entityId ?: door) = tiles.truth.view(id).status
    /** What the tile shows. */
    fun shows(id: String) = taps.view(id, tiles.truth.view(id))
    override suspend fun read(ids: List<String>) = listOfNotNull(found)
    override suspend fun runScene(id: String) = send("run")
    override suspend fun turn(id: String, on: Boolean) = send(if (on) "on" else "off")
    override suspend fun toggle(id: String) = send("toggle")
    override suspend fun move(id: String, to: HaAim) = send(when (to) { HaAim.ON -> "open"; HaAim.OFF -> "close"; HaAim.STOP -> "stop" })
    private suspend fun send(what: String): HaReply { sent += what; return reply() }

    /** Until every tap has run its course. */
    suspend fun done() = jobs.toList().joinAll()
    suspend fun read() = tiles.readAll(listOf(found?.entityId ?: door))

    /** Taps the tile and looks at the question. */
    fun ask(id: String = door): HaDashboardGuard.Question {
      taps.tap(id)
      val q = requireNotNull(taps.question)
      taps.shown(q)
      clock += HaDashboardGate.DOUBLE_TAP_MS
      return q
    }
  }

  private fun card(found: HaClient.EntityState?, s: ControlCenterConfig.Settings = asks, read: Boolean = true,
      car: CcTeslaIds = CcTeslaIds.NONE, block: suspend CoroutineScope.(Card) -> Unit) = runBlocking {
    val card = Card(this, found, s, car)
    if (read) card.read()
    block(card)
  }

  @Test fun `a house door asks, the tile stays as it is, and a yes opens it once`() = card(state(door, "closed", "door")) { c ->
    val q = c.ask()
    assertEquals("Open Back door?", q.title)
    assertEquals("Open", q.confirm)
    assertEquals("Closed", c.status())
    assertEquals(emptyList<String>(), c.sent)
    c.taps.confirm(q)
    c.taps.confirm(q)
    assertEquals(listOf("open"), c.sent)
    assertNull(c.taps.question)
  }

  @Test fun `garages, gates and what is called one ask, an open one to close`() {
    listOf("garage" to "Big", "gate" to "Drive", null to "Garagentor").forEach { (cls, name) ->
      card(state(door, "open", cls, name)) { c ->
        assertEquals("Close $name?", c.ask().title)
        assertEquals(emptyList<String>(), c.sent)
      }
    }
  }

  @Test fun `blinds, lamps and plain switches stay one tap`() {
    (listOf("blind", "shade", "curtain", "shutter", "window").map { state("cover.x", "closed", it, "Garage") to "toggle" } +
        listOf(state("cover.x", "closed", null, "Navigate") to "toggle", state("cover.x", "unknown", "blind") to "toggle",
            state("light.x", "off") to "on", state("switch.x", "on") to "off", state("switch.x", "unavailable") to "toggle"))
        .forEach { (found, want) ->
          card(found) { c ->
            c.taps.tap(found.entityId)
            assertNull("$found", c.taps.question)
            assertEquals("$found", listOf(want), c.sent)
          }
        }
  }

  @Test fun `a moving door stops at once, a moving blind is turned round as before`() {
    listOf("opening", "closing").forEach { now ->
      listOf("door" to "stop", "blind" to "toggle").forEach { (cls, want) ->
        card(state(door, now, cls)) { c ->
          c.taps.tap(door)
          assertNull(c.taps.question)
          assertEquals("$cls $now", listOf(want), c.sent)
        }
      }
    }
    card(state(door, "opening", "door"), kids) { c ->
      c.taps.tap(door)
      assertEquals(emptyList<String>(), c.sent)
    }
  }

  @Test fun `with the garage question off a door is one tap, and a moving one can be stopped`() {
    val off = asks.copy(askGarage = false)
    listOf("closed" to "open", "open" to "close", "opening" to "stop").forEach { (now, want) ->
      card(state(door, now, "door"), off) { c ->
        c.taps.tap(door)
        assertNull(c.taps.question)
        assertEquals(listOf(want), c.sent)
      }
    }
  }

  @Test fun `the water main asks and switches only after the yes`() {
    val water = "switch.water_main"
    card(state(water, "on", name = "Water")) { c ->
      val q = c.ask(water)
      assertEquals("Turn off Water?", q.title)
      assertEquals("On", c.status())
      c.taps.confirm(q)
      assertEquals(listOf("off"), c.sent)
    }
    card(state(water, "on"), asks.copy(askValve = false)) { c ->
      c.taps.tap(water)
      assertEquals(listOf("off"), c.sent)
    }
  }

  @Test fun `a switch or helper that drives a door or lock asks and goes the way it said`() {
    listOf("switch.relay" to "Garage door", "input_boolean.relay" to "Gate", "switch.front_lock" to "Relay 1").forEach { (id, name) ->
      listOf("on" to "off", "off" to "on").forEach { (now, want) ->
        card(state(id, now, name = name)) { c ->
          val q = c.ask(id)
          assertEquals("Turn $want $name?", q.title)
          assertEquals(emptyList<String>(), c.sent)
          c.taps.confirm(q)
          assertEquals(listOf(want), c.sent)
        }
      }
      card(state(id, "off", name = name), kids) { c ->
        c.taps.tap(id)
        assertNull(c.taps.question)
        assertEquals(emptyList<String>(), c.sent)
      }
    }
  }

  @Test fun `a door's light is one tap, a group with a door's switch asks`() {
    card(state("switch.garage_door_light", "off", name = "Garage light")) { c ->
      c.taps.tap("switch.garage_door_light")
      assertNull(c.taps.question)
      assertEquals(listOf("on"), c.sent)
    }
    card(state("switch.all", "on", members = listOf("switch.a"))) { c ->
      c.house["switch.a"] = state("switch.a", "on", name = "Garage door")
      c.taps.tap("switch.all")
      assertEquals("This also opens or closes Garage door.", c.taps.question?.text)
      assertEquals(emptyList<String>(), c.sent)
    }
  }

  @Test fun `Cancel, leaving and a double tap send nothing`() = card(state(door, "closed", "door")) { c ->
    c.ask()
    c.taps.cancel()
    assertNull(c.taps.question)
    c.ask()
    c.taps.dismiss()
    assertNull(c.taps.question)
    c.taps.tap(door)
    val q = requireNotNull(c.taps.question)
    c.taps.shown(q)
    c.taps.confirm(q)
    assertNotNull("the second half of a double tap", c.taps.question)
    assertEquals(emptyList<String>(), c.sent)
  }

  @Test fun `a lost reply is No answer and is not sent again`() = card(state(door, "closed", "door")) { c ->
    c.reply = { HaReply.LOST }
    c.taps.confirm(c.ask())
    c.done()
    assertEquals(listOf("open"), c.sent)
    assertTrue("${c.said}", "No answer" in c.said)
    assertEquals("Closed", c.status())
  }

  @Test fun `while a yes is on its way another tap neither asks nor sends`() = card(state(door, "closed", "door")) { c ->
    val answer = CompletableDeferred<HaReply>()
    c.reply = { answer.await() }
    c.taps.confirm(c.ask())
    c.taps.tap(door)
    assertNull(c.taps.question)
    answer.complete(HaReply.DONE)
    c.done()
    assertEquals(listOf("open"), c.sent)
  }

  @Test fun `a cover nobody has read yet isn't moved`() = card(null, read = false) { c ->
    c.taps.tap(door)
    assertNull(c.taps.question)
    assertEquals(emptyList<String>(), c.sent)
    assertEquals("No answer", c.said.first())
  }

  @Test fun `a door out of reach isn't moved, and its question closes`() = card(state(door, "closed", "door")) { c ->
    c.ask()
    c.found = state(door, "unavailable", "door")
    c.read()
    c.taps.recheck()
    assertNull(c.taps.question)
    c.said.clear()
    c.taps.tap(door)
    assertNull(c.taps.question)
    assertEquals(emptyList<String>(), c.sent)
    assertEquals("No answer", c.said.first())
  }

  @Test fun `kids mode says No answer for what is only out of reach`() =
      card(null, kids, read = false) { c ->
        c.taps.tap(door)
        assertEquals("No answer", c.said.first())
      }

  @Test fun `kids mode keeps the car's switches away before the registry is loaded, not a phone charger`() {
    card(state("switch.tesla_sentry_mode", "on", name = "Sentry mode"), kids) { c ->
      c.taps.tap("switch.tesla_sentry_mode")
      assertEquals(emptyList<String>(), c.sent)
      assertEquals("Not from here", c.said.first())
    }
    card(state("switch.phone_charger", "on", name = "Phone charger"), kids) { c ->
      c.taps.tap("switch.phone_charger")
      assertEquals(listOf("off"), c.sent)
    }
  }

  @Test fun `kids mode keeps the car's own switches away`() {
    val car = CcTeslaIds(car = mapOf(CcCarRole.SENTRY to "switch.guard", CcCarRole.CHARGE_SWITCH to "switch.plug"))
    listOf("switch.guard", "switch.plug").forEach { id ->
      card(state(id, "on"), kids, car = car) { c ->
        c.taps.tap(id)
        assertEquals(id, emptyList<String>(), c.sent)
        assertEquals("Not from here", c.said.first())
      }
      assertTrue(id, HaCardTaps.hidden(id, state(id, "on"), HaDashboardGuard.Rules(kids, car = car)))
      card(state(id, "on"), car = car) { c ->
        c.taps.tap(id)
        assertEquals(id, listOf("off"), c.sent)
      }
    }
  }

  @Test fun `kids mode takes the door and the water away, not the blinds`() {
    fun hidden(id: String, last: HaClient.EntityState?, s: ControlCenterConfig.Settings) =
        HaCardTaps.hidden(id, last, HaDashboardGuard.Rules(s))
    val closed = state(door, "closed", "door")
    assertTrue(hidden(door, closed, kids))
    assertFalse(hidden(door, closed, asks))
    assertFalse(hidden(door, closed, kids.copy(kidsHideGarage = false)))
    assertTrue(hidden("switch.water_main", null, kids))
    assertFalse(hidden("cover.x", state("cover.x", "open", "blind"), kids))
    assertFalse(hidden("light.x", null, kids))
    assertTrue(hidden("lock.front", state("lock.front", "locked"), kids))
    // Switched on from the phone a moment ago, the tile not drawn again yet.
    card(closed, kids) { c ->
      c.taps.tap(door)
      assertNull(c.taps.question)
      assertEquals(emptyList<String>(), c.sent)
      assertEquals("Not from here", c.said.first())
    }
  }

  @Test fun `a lock stays refused`() = card(state("lock.front", "locked")) { c ->
    c.taps.tap("lock.front")
    assertNull(c.taps.question)
    assertEquals(emptyList<String>(), c.sent)
    assertEquals("Not from here", c.said.first())
  }

  // --- scenes, groups, valves, scripts ------------------------------------------------------

  private fun Card.sendsAtOnce(id: String, want: String) {
    taps.tap(id)
    assertNull("$found", taps.question)
    assertEquals("$found", listOf(want), sent)
  }

  private fun Card.text(id: String) = ask(id).text

  @Test fun `a scene with a lock or a door asks every time`() = card(scene("light.a", "lock.front")) { c ->
    repeat(2) {
      val q = c.ask("scene.x")
      assertEquals("Run Movie?", q.title)
      assertEquals("This also locks or unlocks Front.", q.text)
      c.sent.clear()
      c.taps.confirm(q)
      assertEquals(listOf("run"), c.sent)
      c.done()
    }
  }

  @Test fun `a scene of lamps runs at once and nothing is looked up`() = card(scene("light.a", "fan.b")) { c ->
    c.sendsAtOnce("scene.x", "run")
    assertEquals(emptyList<List<String>>(), c.looked)
  }

  @Test fun `a scene's covers are looked up once at the tap, a blind doesn't ask, a door does`() {
    card(scene("cover.a", "cover.b", "light.c")) { c ->
      c.house["cover.a"] = state("cover.a", "open", "blind")
      c.house["cover.b"] = state("cover.b", "open", "shade")
      c.sendsAtOnce("scene.x", "run")
      assertEquals(listOf(listOf("cover.a", "cover.b")), c.looked)
    }
    card(scene("cover.a")) { c ->
      c.house["cover.a"] = state("cover.a", "closed", "door", "Porch")
      assertEquals("This also opens or closes Porch.", c.text("scene.x"))
    }
    card(scene("cover.a")) { c -> assertEquals("nobody knows it", "This also opens or closes A.", c.text("scene.x")) }
  }

  @Test fun `covers Control Center knows are not looked up`() = card(scene("cover.a")) { c ->
    c.registry["cover.a"] = CcEntity("cover.a", "open", mapOf("device_class" to "blind"))
    c.sendsAtOnce("scene.x", "run")
    assertEquals(emptyList<List<String>>(), c.looked)
  }

  @Test fun `what only the registry lists is read, and the answer counts`() {
    val listed = CcEntity("cover.a", "", mapOf("device_class" to "blind"))
    card(scene("cover.a")) { c ->
      c.registry["cover.a"] = listed
      c.house["cover.a"] = state("cover.a", "closed", "garage", "Big")
      assertEquals("This also opens or closes Big.", c.text("scene.x"))
      assertEquals(listOf(listOf("cover.a")), c.looked)
    }
    card(scene("cover.a")) { c ->
      c.registry["cover.a"] = listed
      c.house["cover.a"] = state("cover.a", "open", "blind")
      c.sendsAtOnce("scene.x", "run")
    }
    card(scene("cover.a")) { c ->
      c.registry["cover.a"] = listed
      assertEquals("no answer: it may be a door", "This also opens or closes A.", c.text("scene.x"))
    }
    card(scene("group.more")) { c ->
      c.registry["group.more"] = CcEntity("group.more", "on")
      c.house["group.more"] = state("group.more", "on", name = "Upstairs", members = listOf("light.a"))
      assertEquals("This also changes Upstairs.", c.text("scene.x"))
      assertEquals(listOf(listOf("group.more")), c.looked)
    }
  }

  @Test fun `a switch not read yet is read at the tap, or refused`() {
    card(null, read = false) { c ->
      c.house["switch.water_main"] = state("switch.water_main", "on", name = "Water")
      assertEquals("Turn off Water?", c.ask("switch.water_main").title)
      assertEquals(listOf(listOf("switch.water_main")), c.looked)
    }
    card(null, read = false) { c ->
      c.watched = "switch.x"
      c.taps.tap("switch.x")
      assertNull(c.taps.question)
      assertEquals(emptyList<String>(), c.sent)
      assertEquals("No answer", c.said.first())
    }
    card(state("switch.x", "on")) { c ->
      c.sendsAtOnce("switch.x", "off")
      assertEquals(emptyList<List<String>>(), c.looked)
    }
  }

  @Test fun `a moving group with a cover nobody read stops without waiting for the lookup`() =
      card(state("cover.all", "closing", members = listOf("cover.big"))) { c ->
        c.lookTakes = { CompletableDeferred<Unit>().await() }
        c.sendsAtOnce("cover.all", "stop")
        assertEquals(emptySet<String>(), c.taps.looking)
      }

  @Test fun `a scene without a member list asks once`() = card(state("scene.x", "unknown", name = "Movie")) { c ->
    val q = c.ask("scene.x")
    assertEquals("This page can't see what it controls. It asks only once.", q.text)
    c.taps.confirm(q)
    c.done()
    assertEquals(listOf<List<String>?>(null), c.agreed.map { (it as HaDashboardSession.Action.Scene).members })
    c.sent.clear()
    c.sendsAtOnce("scene.x", "run")
  }

  @Test fun `a scene not read yet is read at the tap, or refused`() {
    card(null, read = false) { c ->
      c.house["scene.x"] = scene("lock.front")
      assertEquals("This also locks or unlocks Front.", c.text("scene.x"))
      assertEquals(listOf(listOf("scene.x")), c.looked)
    }
    card(null, read = false) { c ->
      c.taps.tap("scene.x")
      assertNull(c.taps.question)
      assertEquals(emptyList<String>(), c.sent)
      assertEquals(listOf(listOf("scene.x")), c.looked)
    }
  }

  @Test fun `leaving while the covers are looked up, or a second tap, sends nothing`() = card(scene("cover.a")) { c ->
    val answer = CompletableDeferred<Unit>()
    c.house["cover.a"] = state("cover.a", "open", "blind")
    c.lookTakes = { answer.await() }
    c.taps.tap("scene.x")
    c.taps.tap("scene.x")
    assertEquals(1, c.looked.size)
    c.taps.dismiss()
    answer.complete(Unit)
    c.done()
    assertNull(c.taps.question)
    assertEquals(emptyList<String>(), c.sent)
  }

  @Test fun `a group of lamps is one tap, one with a cover, a lock or something unknown asks`() {
    fun group(vararg members: String) = state("group.x", "on", name = "Downstairs", members = members.toList())
    card(group("light.a", "light.b")) { c -> c.sendsAtOnce("group.x", "off") }
    listOf("cover.a" to "This also opens or closes A.", "lock.front" to "This also locks or unlocks Front.",
        "group.more" to "This also changes More.", "switch.water_main" to "This also controls the water.").forEach { (id, want) ->
      card(group("light.a", id)) { c ->
        val q = c.ask("group.x")
        assertEquals("Turn off Downstairs?", q.title)
        assertEquals(want, q.text)
        assertEquals(emptyList<String>(), c.sent)
        c.taps.confirm(q)
        assertEquals(listOf("off"), c.sent)
      }
    }
    card(group("light.a", "cover.a")) { c ->
      c.house["cover.a"] = state("cover.a", "open", "blind")
      c.sendsAtOnce("group.x", "off")
    }
    card(state("group.x", "on", name = "Downstairs")) { c -> assertEquals("This page can't see what it controls.", c.text("group.x")) }
  }

  @Test fun `an answer that takes too long is not waited for, and starts nothing when it comes`() {
    listOf(scene("cover.a") to null, null to "No answer").forEach { (found, said) ->
      card(found, read = found != null) { c ->
        val late = CompletableDeferred<Unit>()
        c.house["cover.a"] = state("cover.a", "open", "blind")
        c.house["scene.x"] = scene("light.a")
        c.lookTakes = { withContext(NonCancellable) { late.await() } }
        c.taps.tap("scene.x")
        // For the status line only; the card itself hasn't read it.
        c.found = c.house["scene.x"]
        assertEquals(setOf("scene.x"), c.taps.looking)
        withTimeout(5_000) { while (c.taps.looking.isNotEmpty()) delay(5) }
        assertEquals("$found", found != null, c.taps.question != null)
        if (said == null) assertEquals("This also opens or closes A.", c.taps.question?.text)
        else assertEquals(said, c.said.first())
        c.taps.dismiss()
        late.complete(Unit)
        c.done()
        assertNull(c.taps.question)
        assertEquals(emptyList<String>(), c.sent)
      }
    }
  }

  @Test fun `what was read in time counts, what wasn't is not taken for a door`() {
    val blinds = List(10) { "cover.x$it" }
    fun Card.sixInTime(door: String? = null) {
      blinds.forEach { house[it] = state(it, "open", if (it == door) "door" else "blind", if (it == door) "Porch" else "Blind") }
      early = blinds.take(6).toSet()
    }
    listOf(null to "This also opens or closes X6, X7, X8 and 1 more.", "cover.x3" to "This also opens or closes Porch. 4 more couldn't be checked.")
        .forEach { (door, want) ->
          card(scene(*blinds.toTypedArray())) { c ->
            val late = CompletableDeferred<Unit>()
            c.sixInTime(door)
            c.lookTakes = { withContext(NonCancellable) { late.await() } }
            c.taps.tap("scene.x")
            // Whatever fails here, the lookup must end, or the test would wait for it forever.
            try {
              withTimeout(5_000) { while (c.taps.looking.isNotEmpty()) delay(5) }
              assertEquals("one round for all ten", listOf(blinds), c.looked)
              assertEquals(want, c.taps.question?.text)
            } finally { late.complete(Unit) }
            c.done()
            c.taps.recheck()
            assertEquals("a late answer changes nothing", want, c.taps.question?.text)
            assertEquals(emptyList<String>(), c.sent)
          }
        }
    // Leaving the page meanwhile: nothing is asked or sent, however much was read.
    card(scene(*blinds.toTypedArray())) { c ->
      val late = CompletableDeferred<Unit>()
      c.sixInTime()
      c.lookTakes = { withContext(NonCancellable) { late.await() } }
      c.taps.tap("scene.x")
      c.taps.dismiss()
      late.complete(Unit)
      c.done()
      assertNull(c.taps.question)
      assertEquals(emptyList<String>(), c.sent)
    }
  }

  @Test fun `Sending is said after 300 ms, but a second tap is refused at once`() = card(scene("cover.a")) { c ->
    val answer = CompletableDeferred<Unit>()
    val later = CompletableDeferred<Unit>()
    val waits = mutableListOf<Long>()
    c.house["cover.a"] = state("cover.a", "open", "blind")
    c.lookTakes = { withContext(NonCancellable) { answer.await() } }
    c.sayingWaits = { waits += it; later.await() }
    val before = c.shows("scene.x")
    c.taps.tap("scene.x")
    c.taps.tap("scene.x")
    assertEquals("one lookup", 1, c.looked.size)
    assertEquals(listOf(300L), waits)
    assertEquals("nothing changes yet", before, c.shows("scene.x"))
    later.complete(Unit)
    // Shorter than the limit of the lookup, which would end it too.
    withTimeout(LOOK_MS) { while (c.shows("scene.x").status != "Sending…") yield() }
    answer.complete(Unit)
    c.done()
    assertEquals("Scene", c.shows("scene.x").status)
    assertEquals(listOf("run"), c.sent)
  }

  @Test fun `a short lookup, or one that was left, never says Sending`() {
    listOf(false, true).forEach { left ->
      card(scene("cover.a")) { c ->
        val answer = CompletableDeferred<Unit>()
        val later = CompletableDeferred<Unit>()
        c.house["cover.a"] = state("cover.a", "open", "blind")
        c.lookTakes = { answer.await() }
        c.sayingWaits = { later.await() }
        c.taps.tap("scene.x")
        if (left) c.taps.dismiss() else answer.complete(Unit)
        withTimeout(5_000) { while (c.taps.looking.isNotEmpty()) yield() }
        later.complete(Unit)
        c.done()
        assertEquals("left=$left", "Scene", c.shows("scene.x").status)
        assertEquals("left=$left", if (left) emptyList<String>() else listOf("run"), c.sent)
      }
    }
  }

  @Test fun `only the tile that is looked up waits, and a question elsewhere ends the waiting`() = card(scene("cover.a")) { c ->
    val answer = CompletableDeferred<Unit>()
    c.house["cover.a"] = state("cover.a", "open", "blind")
    c.lookTakes = { answer.await() }
    c.taps.tap("scene.x")
    c.taps.tap("light.b")
    assertEquals("another tile works", listOf("toggle"), c.sent)
    assertEquals(setOf("scene.x"), c.taps.looking)
    c.found = state(door, "closed", "door")
    c.read()
    c.watched = "scene.x"
    c.said.clear()
    val q = c.ask()
    assertEquals(emptySet<String>(), c.taps.looking)
    assertEquals("the dropped tap says so", "No answer", c.said.first())
    answer.complete(Unit)
    c.done()
    assertEquals(q, c.taps.question)
    assertEquals(listOf("toggle"), c.sent)
  }

  @Test fun `a group of covers or switches is as harmless as what is in it`() {
    val all = state("cover.all", "open", name = "All covers", members = listOf("cover.a", "cover.big"))
    card(all) { c ->
      c.house["cover.a"] = state("cover.a", "open", "blind")
      c.house["cover.big"] = state("cover.big", "closed", "garage", "Big")
      val q = c.ask("cover.all")
      assertEquals("Close All covers?", q.title)
      assertEquals("This also opens or closes Big.", q.text)
      c.taps.confirm(q)
      assertEquals(listOf("close"), c.sent)
    }
    card(all) { c ->
      listOf("cover.a", "cover.big").forEach { c.house[it] = state(it, "open", "blind") }
      c.sendsAtOnce("cover.all", "toggle")
    }
    val moving = state("cover.all", "opening", members = listOf("cover.big"))
    listOf("garage" to "stop", "blind" to "toggle").forEach { (cls, want) ->
      card(moving) { c ->
        c.registry["cover.big"] = CcEntity("cover.big", "opening", mapOf("device_class" to cls))
        c.sendsAtOnce("cover.all", want)
      }
    }
    card(moving, kids) { c ->
      c.house["cover.big"] = state("cover.big", "opening", "garage")
      c.taps.tap("cover.all")
      assertEquals(emptyList<String>(), c.sent)
      assertEquals("Not from here", c.said.first())
    }
    card(state("switch.all", "on", members = listOf("switch.lamp", "switch.water_main"))) { c ->
      c.house["switch.lamp"] = state("switch.lamp", "on", name = "Lamp")
      assertEquals("This also controls the water.", c.text("switch.all"))
    }
    // Inside a scene too.
    card(scene("cover.all")) { c ->
      c.house["cover.all"] = all
      c.house["cover.a"] = state("cover.a", "open", "blind")
      c.house["cover.big"] = state("cover.big", "closed", "garage", "Big")
      assertEquals("This also opens or closes Big.", c.text("scene.x"))
      assertEquals(listOf(listOf("cover.all"), listOf("cover.a", "cover.big")), c.looked)
    }
  }

  private val whatIsPorch = "Home Assistant doesn't say whether Porch is a blind or a door. It asks only once."

  @Test fun `a cover that doesn't say what it is asks once in a scene or group, and again for another one`() {
    listOf(scene("cover.a", "light.b") to "run", state("cover.all", "closed", members = listOf("cover.a")) to "toggle",
        state("group.x", "off", members = listOf("light.b", "cover.a")) to "on").forEach { (found, want) ->
      card(found) { c ->
        val id = found.entityId
        c.house["cover.a"] = state("cover.a", "closed", name = "Porch")
        val q = c.ask(id)
        assertEquals(whatIsPorch, q.text)
        c.taps.confirm(q)
        assertEquals(1, c.sent.size)
        c.done()
        c.read()
        c.sent.clear()
        c.sendsAtOnce(id, want)
        c.house["cover.a"] = state("cover.a", "closed", "door", "Porch")
        repeat(2) {
          c.done()
          c.read()
          c.sent.clear()
          val door = c.ask(id)
          assertEquals("This also opens or closes Porch.", door.text)
          c.taps.confirm(door)
          assertEquals(1, c.sent.size)
        }
        // The class goes missing again: the old yes is gone for good.
        c.done()
        c.read()
        c.house["cover.a"] = state("cover.a", "closed", name = "Porch")
        assertEquals(whatIsPorch, c.ask(id).text)
        assertEquals(setOf("cover.a"), c.doors)
      }
    }
  }

  @Test fun `kids mode refuses what moves such a cover, whatever was agreed to before`() =
      listOf(scene("cover.a"), state("cover.all", "closed", members = listOf("cover.a"))).forEach { found ->
        card(found) { c ->
          c.house["cover.a"] = state("cover.a", "closed", name = "Porch")
          c.taps.confirm(c.ask(found.entityId))
          c.done()
          c.read()
          c.sent.clear()
          c.settings = kids
          c.taps.tap(found.entityId)
          assertNull(c.taps.question)
          assertEquals(emptyList<String>(), c.sent)
          assertEquals("Not from here", c.said.last())
        }
      }

  @Test fun `a moving group with such a cover is stopped, not turned round`() =
      card(state("cover.all", "opening", members = listOf("cover.a"))) { c ->
        c.registry["cover.a"] = CcEntity("cover.a", "opening", mapOf("friendly_name" to "Porch"))
        c.sendsAtOnce("cover.all", "stop")
      }

  @Test fun `kids mode reads the switches of a scene or group, and refuses when it can't`() {
    listOf(scene("switch.a") to "run", state("group.x", "on", members = listOf("switch.a")) to "off").forEach { (found, want) ->
      card(found, kids) { c ->
        c.house["switch.a"] = state("switch.a", "on", name = "Lamp")
        c.sendsAtOnce(found.entityId, want)
      }
      card(found, kids) { c ->
        c.house["switch.a"] = state("switch.a", "on", name = "Tesla sentry mode")
        c.taps.tap(found.entityId)
        assertEquals("Not from here", c.said.first())
        assertEquals(emptyList<String>(), c.sent)
      }
      card(found, kids) { c ->
        c.taps.tap(found.entityId)
        assertEquals("No answer", c.said.first())
        assertEquals(emptyList<String>(), c.sent)
      }
      // Outside kids mode one that can't be read asks, like a cover.
      card(found) { c ->
        assertEquals("This also changes A.", c.text(found.entityId))
        assertEquals(emptyList<String>(), c.sent)
      }
      card(found) { c ->
        c.house["switch.a"] = state("switch.a", "on", name = "Lamp")
        c.sendsAtOnce(found.entityId, want)
      }
    }
  }

  @Test fun `a double tap on a running script named after a door only stops it`() =
      card(state("script.x", "on", name = "Front door")) { c ->
        val answer = CompletableDeferred<HaReply>()
        c.reply = { answer.await() }
        c.taps.tap("script.x")
        c.taps.tap("script.x")
        answer.complete(HaReply.DONE)
        c.done()
        assertEquals(listOf("off"), c.sent)
      }

  @Test fun `a script not read yet is read at the tap, or refused`() {
    card(null, read = false) { c ->
      c.house["script.x"] = state("script.x", "off", name = "Unlock all")
      assertEquals("Run Unlock all?", c.ask("script.x").title)
    }
    card(null, read = false) { c ->
      c.taps.tap("script.x")
      assertNull(c.taps.question)
      assertEquals(emptyList<String>(), c.sent)
      assertEquals(listOf(listOf("script.x")), c.looked)
    }
  }

  @Test fun `a valve asks and goes the way the question said`() {
    listOf(Triple("open", "Shut off Main?", "close"), Triple("closed", "Turn Main back on?", "open")).forEach { (now, title, want) ->
      card(state("valve.main", now, "water", "Main")) { c ->
        val q = c.ask("valve.main")
        assertEquals(title, q.title)
        c.taps.confirm(q)
        assertEquals(listOf(want), c.sent)
      }
    }
    card(null, read = false) { c ->
      c.taps.tap("valve.main")
      assertEquals(emptyList<String>(), c.sent)
    }
  }

  @Test fun `a script asks only by its name`() {
    listOf("Front door", "Unlock all", "Alarm on").forEach { name ->
      card(state("script.x", "off", name = name)) { c ->
        val q = c.ask("script.x")
        assertEquals("Run $name?", q.title)
        c.taps.confirm(q)
        assertEquals(listOf("on"), c.sent)
      }
    }
    listOf("Good night", "Doorbell light").forEach { name -> card(state("script.x", "off", name = name)) { it.sendsAtOnce("script.x", "on") } }
    card(state("script.x", "on", name = "Front door")) { it.sendsAtOnce("script.x", "off") }
  }

  @Test fun `kids mode refuses what would ask`() {
    listOf(scene("lock.front"), scene("cover.a"), state("scene.x", "unknown", name = "Movie"),
        state("group.x", "on", members = listOf("cover.a")), state("group.x", "on"), state("valve.main", "open"),
        state("script.x", "off", name = "Front door")).forEach { found ->
      card(found, kids) { c ->
        c.taps.tap(found.entityId)
        assertNull("$found", c.taps.question)
        assertEquals("$found", emptyList<String>(), c.sent)
        assertEquals("$found", "Not from here", c.said.first())
      }
    }
    card(scene("light.a"), kids) { it.sendsAtOnce("scene.x", "run") }
    card(state("group.x", "on", members = listOf("light.a")), kids) { it.sendsAtOnce("group.x", "off") }
  }

  @Test fun `only a real list counts as members`() {
    assertEquals(listOf("light.a", "cover.b"), scene("light.a", "cover.b").members)
    assertNull(state("scene.x", "unknown").members)
    assertNull(HaClient.parseState(JSONObject("""{"entity_id":"scene.x","attributes":{"entity_id":"all"}}""")).members)
  }

  private companion object { const val LOOK_MS = 200L }
}
