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
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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

  private fun state(id: String, raw: String, cls: String? = null, name: String = "Back door") =
      HaClient.parseState(JSONObject().put("entity_id", id).put("state", raw)
          .put("attributes", JSONObject().put("friendly_name", name).putOpt("device_class", cls)))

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
    val taps = HaCardTaps({ tiles.truth }, { HaDashboardGuard.Rules(settings, car = car) }, { clock },
        onTap = { id, to -> jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) { tiles.tap(id, to) } },
        onRefuse = { id, kids -> jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) { tiles.refuse(id, kids) } })

    private fun note() { said += status() }
    fun status(id: String = found?.entityId ?: door) = tiles.truth.view(id).status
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
}
