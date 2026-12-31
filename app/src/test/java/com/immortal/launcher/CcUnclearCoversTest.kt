/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.CcPolicy.Ask
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [CcUnclear] in Control Center, on the phone and by voice. The page and Home's card: [HaDashboardGuardTest], [HaCardTapsTest]. */
class CcUnclearCoversTest {
  private val full = ControlCenterConfig.Settings()
  private val kids = full.copy(portalMode = ControlCenterConfig.MODE_KIDS)

  private fun cover(id: String, name: String, cls: String? = null, vararg members: String) = CcEntity("cover.$id", "closed",
      mapOf("friendly_name" to name, "device_class" to cls) + if (members.isEmpty()) emptyMap() else mapOf("entity_id" to members.toList()))
  private fun scene(vararg members: String) = CcEntity("scene.x", "x", mapOf("friendly_name" to "Quiet", "entity_id" to members.toList()))

  private val porch = cover("porch", "Porch")
  private val side = cover("side", "Side")
  private val blind = cover("blind", "Blind", "blind")
  private val all = cover("all", "All covers", null, porch.id, blind.id)
  private val outer = cover("outer", "Outer", null, all.id)
  private val house = listOf(porch, side, blind, all, outer).associateBy { it.id }

  /** Each moves the porch and nothing else in doubt. */
  private val moves = listOf(scene("light.a", porch.id), scene(outer.id), all, outer)
  private fun call(e: CcEntity) = if (e.domain == "scene") CcCalls.run(e) else CcCalls.coverOpen(e)
  private fun ask(e: CcEntity, seen: Set<String> = emptySet(), s: ControlCenterConfig.Settings = full, entities: Map<String, CcEntity> = house) =
      CcPolicy.ask(e, call(e), s, seen, entities)
  private fun yes(e: CcEntity, entities: Map<String, CcEntity> = house) = CcPolicy.yesTo(e, call(e), entities)

  @Test fun `its own tile stays one tap, for a child too`() = listOf(full, kids).forEach { s ->
    listOf(CcCalls.coverOpen(porch), CcCalls.coverClose(porch), CcCalls.coverPosition(porch, 40)).forEach {
      assertEquals(Ask.NONE, CcPolicy.ask(porch, it, s, entities = house))
      assertNull(CcPolicy.refusal(porch, it, s, confirmed = false, entities = house) { emptySet() })
    }
    assertNull("nothing to remember", yes(porch))
  }

  @Test fun `a scene or group that moves it asks until the household said yes`() = moves.forEach { e ->
    assertTrue(e.id, ask(e) != Ask.NONE)
    assertNotNull(e.id, CcPolicy.refusal(e, call(e), full, confirmed = false, entities = house) { emptySet() })
    val seen = setOf(requireNotNull(yes(e)))
    assertEquals(e.id, Ask.NONE, ask(e, seen))
    assertNull(e.id, CcPolicy.refusal(e, call(e), full, confirmed = false, entities = house) { seen })
    assertTrue("having run it before the question existed is no yes", ask(e, setOf(e.id)) != Ask.NONE)
    if (e.domain == "cover") assertEquals("stopping never asks", Ask.NONE, CcPolicy.ask(e, CcCalls.coverStop(e), full, entities = house))
  }

  @Test fun `the yes is for that scene or group and exactly those covers`() {
    val keys = moves.map { requireNotNull(yes(it)) }
    assertEquals("none covers another", moves.map { it.id }.toSet().size, keys.toSet().size)
    val more = scene("light.a", porch.id, side.id)
    assertTrue(ask(more, setOf(requireNotNull(yes(scene("light.a", porch.id))))) != Ask.NONE)
    assertEquals("the order doesn't matter", yes(more), yes(scene(side.id, porch.id, "light.b")))
    val grown = house + (all.id to cover("all", "All covers", null, porch.id, side.id))
    moves.drop(1).forEach { assertTrue(it.id, ask(grown[it.id] ?: it, keys.toSet(), entities = grown) != Ask.NONE) }
  }

  @Test fun `once it says it is a door the yes is void, once it is a blind nothing asks`() = moves.forEach { e ->
    val seen = setOf(requireNotNull(yes(e)))
    for (cls in listOf("door", "garage", "gate")) {
      val now = house + (porch.id to cover("porch", "Porch", cls))
      assertTrue("${e.id} $cls", ask(e, seen, entities = now) != Ask.NONE)
      assertEquals("${e.id} $cls: a yes to a door is never kept", if (e.domain == "scene") e.id else null, yes(e, now))
      assertTrue(ask(e, seen + setOfNotNull(yes(e, now)), entities = now) != Ask.NONE)
      assertTrue(CcPhonePolicy.ask(e, call(e), full, now) { seen } != Ask.NONE)
    }
    assertEquals(e.id, Ask.NONE, ask(e, entities = house + (porch.id to cover("porch", "Porch", "blind"))))
  }

  @Test fun `beside a door, a script or something nobody knows no yes is kept`() {
    val lock = CcEntity("lock.front", "locked")
    val entities = house + (lock.id to lock)
    for (more in listOf(lock.id, "cover.gone", "switch.gone", "script.a", "button.a", "input_button.a", "automation.a", "scene.a", "group.a")) {
      val e = scene(porch.id, more)
      assertEquals(more, e.id, yes(e, entities))
      assertTrue(more, ask(e, setOf(e.id, "unclear:${e.id}=${porch.id}"), entities = entities) != Ask.NONE)
    }
    assertNull(yes(cover("odd", "Odd", null, porch.id, "cover.gone")))
  }

  @Test fun `one called a door asks every time and doesn't promise otherwise`() {
    val named = listOf("front" to "Front door", "front_door" to "Front", "x" to "Tor", "x" to "Doors").map { (id, name) -> cover(id, name) }
    for (door in named) {
      val g = cover("all", "All covers", null, blind.id, door.id)
      val entities = listOf(door, blind, g).associateBy { it.id }
      for (e in listOf(scene("light.a", door.id), scene(g.id), g)) {
        assertNull("${door.name} ${e.id}", CcUnclear.yes(e, entities))
        val seen = setOfNotNull(e.id, yes(e, entities), "unclear:${e.id}=${door.id}")
        assertTrue("${door.name} ${e.id}", ask(e, seen, entities = entities) != Ask.NONE)
        assertEquals("Home Assistant doesn't say whether ${door.name} is a blind or a door.", CcPhonePolicy.prompt(e, call(e), Ask.CONFIRM, "Y", entities).second)
      }
      val d = haDetail(door.id, state = "closed", name = door.name)
      val page = haHouse(haArea("hall", d))
      val v = HaDashboardGuard.decide(HaDashboardSession.Action.Scene("scene.x", "Quiet", listOf(door.id)), page,
          HaDashboardGuard.Rules(full, setOf("scene.x", "unclear:scene.x=${door.id}"))) as HaDashboardGuard.Verdict.Ask
      assertEquals("Home Assistant doesn't say whether ${door.name} is a blind or a door.", v.question.text)
      assertNull((v.question.action as HaDashboardSession.Action.Scene).yes)
    }
  }

  @Test fun `kids mode refuses it and goes by no yes`() = moves.forEach { e ->
    val seen = setOf(requireNotNull(yes(e)))
    for (confirmed in listOf(false, true)) assertNotNull(e.id, CcPolicy.refusal(e, call(e), kids, confirmed, house) { seen })
    val shown = kids.copy(kidsHideGarage = false)
    assertTrue("a parent left the garage visible: it asks each time", ask(e, seen, shown) != Ask.NONE)
    assertNull(CcPolicy.refusal(e, call(e), shown, confirmed = true, entities = house) { seen })
    val phone = { confirmed: Boolean -> CcPhonePolicy.refusal(e, call(e), kids, confirmed, house) { seen } }
    assertTrue("the phone asks each time", CcPhonePolicy.ask(e, call(e), kids, house) { seen } != Ask.NONE)
    assertNotNull(phone(false))
    assertNull(phone(true))
    assertEquals("and once outside kids mode", Ask.NONE, CcPhonePolicy.ask(e, call(e), full, house) { seen })
  }

  @Test fun `the question says what is in doubt`() {
    val one = "Home Assistant doesn't say whether Porch is a blind or a door."
    val once = "$one It asks only once."
    moves.forEach { e ->
      assertEquals(once, CcPhonePolicy.prompt(e, call(e), Ask.CONFIRM, "Y", house).second)
      assertEquals(one, CcPhonePolicy.prompt(e, call(e), Ask.CONFIRM, "Y", house, once = false).second)
    }
    assertEquals(once, CcModalLogic.sceneBody(moves[0], house))
    assertEquals(one, CcModalLogic.sceneBody(moves[0], house, once = false))
    assertEquals(once, CcModalLogic.openingWords(all, CcCalls.coverOpen(all), camera = false, house, once = true).body)
    assertEquals("by voice", one, CcModalLogic.openingWords(porch, CcCalls.coverOpen(porch), camera = false, house, once = true).body)
    assertEquals("Home Assistant doesn't say whether Porch and Side are blinds or doors. It asks only once.",
        CcModalLogic.sceneBody(scene(side.id, porch.id), house))
    val five = List(5) { cover("c$it", "C$it") }
    assertEquals("Home Assistant doesn't say whether C0, C1, C2 and 2 more are blinds or doors. It asks only once.",
        CcModalLogic.sceneBody(scene(*five.map { it.id }.toTypedArray()), five.associateBy { it.id }))
    assertEquals(listOf("Sets 1 blind", "Sets 1 other device"), CcModalLogic.sceneLines(listOf(porch.id, blind.id), house).map { it.text })
  }

  @Test fun `by voice only the ones that are clearly blinds move when nobody named them`() {
    fun items(named: Boolean) = listOf(porch, blind).map { CcHomeItem(it, CcCalls.coverOpen(it), null, named) }
    fun split(named: Boolean, s: ControlCenterConfig.Settings) = CcHomeRoute.split(items(named), s, house) { emptySet() }
    assertEquals(listOf(blind), split(false, full).run.map { it.entity })
    assertEquals(listOf(porch), split(false, full).confirm.map { it.entity })
    assertEquals(listOf(porch), split(false, kids).refused.map { it.item.entity })
    assertEquals("called by its name", listOf(porch, blind), split(true, full).run.map { it.entity })
    val stop = CcHomeItem(porch, CcCalls.coverStop(porch), null, named = false)
    assertEquals(listOf(stop), CcHomeRoute.split(listOf(stop), full, house) { emptySet() }.run)
    val meant = CcHomeItem(all, CcCalls.coverOpen(all), null, named = false)
    assertEquals("the yes was to the group by its name", listOf(meant),
        CcHomeRoute.split(listOf(meant), full, house) { setOf(requireNotNull(yes(all))) }.confirm)
    val group = CcHomeItem(all, CcCalls.coverOpen(all), null)
    assertEquals(listOf(group), CcHomeRoute.split(listOf(group), full, house) { emptySet() }.confirm)
    assertEquals(listOf(group), CcHomeRoute.split(listOf(group), full, house) { setOf(requireNotNull(yes(all))) }.run)
  }

  @Test fun `the voice command knows whether a cover was named`() {
    val shade = cover("study", "Study", "shade")
    val s = CcUiState(entities = listOf(porch, shade).associateBy { it.id })
    fun named(text: String) = (CcHomeCommand.resolve(s, CcHomeRequest(text)) as CcHomeIntent.Act).items.associate { it.entity.id to it.named }
    assertEquals(mapOf(porch.id to false, shade.id to false), named("open all the blinds in the house"))
    assertEquals(mapOf(porch.id to true), named("open the porch"))
  }

  private fun rig(s: ControlCenterConfig.Settings) = CcEngineRig { settings = s }.apply {
    fun e(name: String, vararg members: String) = JSONObject().put("s", "closed").put("a", JSONObject().put("friendly_name", name)
        .also { if (members.isNotEmpty()) it.put("entity_id", JSONArray(members.toList())) })
    connectLive(entities = JSONObject(CcEngineRig.ENTITIES.toString()).also {
      it.getJSONObject("a").put(porch.id, e("Porch")).put(all.id, e("All covers", porch.id)).put("scene.x", e("Quiet", porch.id))
    })
  }

  @Test fun `the engine keeps the yes, outside kids mode only`() = listOf(full, kids.copy(kidsHideGarage = false)).forEach { s ->
    val r = rig(s)
    val group = r.state.entity(all.id)!!
    val run = r.state.entity("scene.x")!!
    assertFalse(r.engine.send(CcCalls.coverOpen(group), true, null, false))
    assertFalse(r.engine.runScene(run, confirmed = false))
    assertEquals(emptySet<String>(), r.host.scenes)
    assertTrue("nobody says what was asked", r.engine.send(CcCalls.coverOpen(group), true, null, true) && r.engine.runScene(run, confirmed = true))
    r.sched.runDue()
    assertEquals(emptySet<String>(), r.host.scenes)
    repeat(2) {
      assertTrue(r.engine.send(CcCalls.coverOpen(group), true, null, true, asked = CcUnclear.asked(group, r.state.sceneMembers)))
      assertTrue(r.engine.runScene(run, confirmed = true, asked = CcUnclear.asked(run, r.state.sceneMembers)))
    }
    r.sched.runDue()
    assertEquals(if (s.kids) emptySet<String>() else setOf("unclear:cover.all=cover.porch", "unclear:scene.x=cover.porch"), r.host.scenes)
    assertEquals(!s.kids, r.engine.send(CcCalls.coverClose(group), true, null, false))
    assertEquals(!s.kids, r.engine.runScene(run, confirmed = false))
  }

  @Test fun `a yes is deleted once the cover shows a door class, and doesn't come back when the class goes missing`() {
    val r = rig(full)
    fun runs() = r.engine.runScene(r.state.entity("scene.x")!!, confirmed = false)
    fun opens() = r.engine.send(CcCalls.coverOpen(r.state.entity(all.id)!!), true, null, false)
    fun change(sign: String, attrs: Any) {
      r.event("subscribe_entities", JSONObject().put("c", JSONObject().put(porch.id, JSONObject().put(sign, JSONObject().put("a", attrs)))))
      r.advance(CcEngine.FLUSH_MS)
    }
    val kept = "unclear:scene.other=cover.side"
    r.host.scenes += setOf(kept, "scene.evening")
    r.host.scenes += moves.filter { it.id == "scene.x" || it.id == all.id }.map { "unclear:${it.id}=${porch.id}" }
    r.sched.runDue()
    assertTrue(runs() && opens())
    change("+", JSONObject().put("device_class", "garage"))
    assertEquals("garage", r.state.entity(porch.id)!!.deviceClass)
    assertFalse(runs() || opens())
    change("-", JSONArray(listOf("device_class")))
    assertNull(r.state.entity(porch.id)!!.deviceClass)
    assertFalse("it asks again", runs() || opens())
    assertEquals("only what was about that cover is gone", setOf(kept, "scene.evening"), r.host.scenes)
  }

  @Test fun `a yes is for the covers that were named, when others are there by then it asks again`() {
    val r = rig(full)
    val group = r.state.entity(all.id)!!
    val asked = CcUnclear.asked(group, r.state.sceneMembers)
    r.event("subscribe_entities", JSONObject().put("a", JSONObject().put(side.id, JSONObject().put("s", "closed").put("a", JSONObject().put("friendly_name", "Side"))))
        .put("c", JSONObject().put(all.id, JSONObject().put("+", JSONObject().put("a", JSONObject().put("entity_id", JSONArray(listOf(porch.id, side.id))))))
            .put("scene.x", JSONObject().put("+", JSONObject().put("a", JSONObject().put("entity_id", JSONArray(listOf(side.id))))))))
    r.advance(CcEngine.FLUSH_MS)
    val sent = r.ws.sent.size
    val now = r.state.entity(all.id)!!
    assertFalse(r.engine.send(CcCalls.coverOpen(now), true, null, true, asked = asked))
    assertFalse(r.engine.runScene(r.state.entity("scene.x")!!, confirmed = true, asked = asked))
    r.sched.runDue()
    assertEquals(sent, r.ws.sent.size)
    assertEquals(emptySet<String>(), r.host.scenes)
    assertTrue(r.engine.send(CcCalls.coverOpen(now), true, null, true, asked = CcUnclear.asked(now, r.state.sceneMembers)))
    r.sched.runDue()
    assertEquals(setOf("unclear:cover.all=cover.porch,cover.side"), r.host.scenes)
  }

  @Test fun `the phone's ticket is only good for the covers it was given for`() = moves.forEach { e ->
    val confirm = CcRemoteConfirm()
    val then = CcPhonePolicy.ticketFor("key", e, house)
    val ticket = confirm.issue("phone", then, 0L)
    for (now in listOf(house + (all.id to cover("all", "All covers", null, porch.id, side.id)),
        house + (porch.id to cover("porch", "Porch", "door")))) {
      if (e == moves[0] && now[porch.id] == porch) continue // the other cover isn't in this scene
      assertFalse(e.id, confirm.redeem(ticket, "phone", CcPhonePolicy.ticketFor("key", now[e.id] ?: e, now), 1L))
    }
    assertTrue(confirm.redeem(ticket, "phone", CcPhonePolicy.ticketFor("key", e, house), 1L))
  }

  @Test fun `a class that is gone before the screen is updated deletes the yes all the same`() {
    val r = rig(full)
    r.host.scenes += "unclear:scene.x=cover.porch"
    for ((sign, attrs) in listOf("+" to JSONObject().put("device_class", "door"), "-" to JSONArray(listOf("device_class"))))
      r.event("subscribe_entities", JSONObject().put("c", JSONObject().put(porch.id, JSONObject().put(sign, JSONObject().put("a", attrs)))))
    r.advance(CcEngine.FLUSH_MS)
    assertEquals(emptySet<String>(), r.host.scenes)
  }

  @Test fun `a hidden cover's class from the registry deletes the yes`() {
    val r = CcEngineRig()
    r.host.scenes += listOf("unclear:scene.x=cover.back", "unclear:scene.x=cover.porch")
    r.engine.setVisible(true); r.sched.runDue(); r.authenticate()
    r.reply("config/floor_registry/list", CcEngineRig.FLOORS)
    r.reply("config/area_registry/list", CcEngineRig.AREAS)
    r.reply("config/device_registry/list", JSONArray())
    r.reply("config/entity_registry/list", JSONArray("""[{"entity_id":"light.kitchen"},{"entity_id":"cover.back","hidden_by":"user"}]"""))
    r.reply("config/entity_registry/get_entries", JSONObject("""{"cover.back":{"device_class":"door","original_device_class":null}}"""))
    assertEquals(setOf("unclear:scene.x=cover.porch"), r.host.scenes)
    r.engine.remember("unclear:scene.x=cover.back")
    r.sched.runDue()
    assertEquals("nor does it come back", setOf("unclear:scene.x=cover.porch"), r.host.scenes)
  }

  @Test fun `the page deletes it too, from the stored answers`() {
    val c = PrefsPortal().context
    fun house(cls: String?) = haHouse(haArea("hall", haDetail(all.id, state = "closed").copy(members = listOf(porch.id))))
        .copy(members = listOf(haDetail(porch.id, state = "closed", cls = cls, name = "Porch")))
    fun tap(cls: String?): HaDashboardGuard.Verdict = house(cls).let { h ->
      forgetDoors(c, h)
      HaDashboardGuard.decide(HaDashboardSession.Action.Tap(h.areas[0].details[0]), h, HaDashboardGuard.Rules(full, ControlCenterConfig.scenesSeen(c)))
    }
    ControlCenterConfig.markSceneSeen(c, "scene.evening")
    rememberYes(c, (tap(null) as HaDashboardGuard.Verdict.Ask).question.action, keep(c))
    assertTrue(tap(null) is HaDashboardGuard.Verdict.Send)
    assertTrue(tap("garage") is HaDashboardGuard.Verdict.Ask)
    assertTrue("the class went missing", tap(null) is HaDashboardGuard.Verdict.Ask)
    assertEquals(setOf("scene.evening"), ControlCenterConfig.scenesSeen(c))
  }

  private fun keep(c: android.content.Context): (String) -> Unit = { ControlCenterConfig.markSceneSeen(c, it) }

  @Test fun `a yes from the page, the card or the phone goes by what the engine knows by now`() {
    val key = requireNotNull(yes(moves[0]))
    val r = rig(full)
    fun stored(yes: String): Boolean { r.engine.remember(yes); r.sched.runDue(); return yes in r.host.scenes }
    r.event("subscribe_entities", JSONObject().put("c", JSONObject().put(porch.id, JSONObject().put("+", JSONObject().put("a", JSONObject().put("device_class", "garage"))))))
    assertNull("the screen doesn't have it yet", r.state.entity(porch.id)!!.deviceClass)
    assertFalse("what the engine deleted doesn't come back", stored(key))
    assertTrue(stored("unclear:scene.x=cover.side"))
    assertTrue("nothing about a cover", stored("scene.evening"))
    r.event("subscribe_entities", JSONObject().put("c", JSONObject().put(porch.id, JSONObject().put("-", JSONObject().put("a", JSONArray(listOf("device_class")))))))
    assertTrue("asked again, it counts", stored(key))
    val c = PrefsPortal().context
    val passed = ArrayList<String>()
    rememberYes(c, HaDashboardSession.Action.Tap(haDetail(all.id, state = "closed"), yes = key)) { passed += it }
    assertEquals(listOf(key), passed)
    assertEquals("nothing is stored beside the check", emptySet<String>(), ControlCenterConfig.scenesSeen(c))
  }

  @Test fun `the engine sends nothing for a child while the garage is hidden`() {
    val r = rig(kids).apply { host.scenes += setOf("unclear:cover.all=cover.porch", "unclear:scene.x=cover.porch") }
    val sent = r.ws.sent.size
    for (yes in listOf(false, true)) {
      assertFalse(r.engine.send(CcCalls.coverOpen(r.state.entity(all.id)!!), true, null, yes))
      assertFalse(r.engine.runScene(r.state.entity("scene.x")!!, confirmed = yes))
    }
    r.sched.runDue()
    assertEquals(sent, r.ws.sent.size)
  }

  @Test fun `a yes on the page or on Home's card counts in Control Center`() {
    val c = PrefsPortal().context
    val key = requireNotNull(yes(all))
    val tap = HaDashboardSession.Action.Tap(haDetail(all.id, state = "closed"), yes = key)
    ControlCenterConfig.setPortalMode(c, ControlCenterConfig.MODE_KIDS)
    rememberYes(c, tap, keep(c))
    assertEquals("not a child's", emptySet<String>(), ControlCenterConfig.scenesSeen(c))
    ControlCenterConfig.setPortalMode(c, ControlCenterConfig.MODE_FULL)
    rememberYes(c, tap, keep(c))
    assertEquals(Ask.NONE, ask(all, ControlCenterConfig.scenesSeen(c)))
    rememberYes(c, HaDashboardSession.Action.Tap(haDetail("light.a")))
    assertEquals(setOf(key), ControlCenterConfig.scenesSeen(c))
  }
}
