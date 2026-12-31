/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** In kids mode a scene or script must not open what kids mode hides, not even after a yes. */
class ControlCenterKidsSceneTest {
  private val full = ControlCenterConfig.Settings()
  private val kids = full.copy(portalMode = ControlCenterConfig.MODE_KIDS)
  private val entities = listOf(CcEntity("cover.garage", "closed", mapOf("device_class" to "garage")),
      CcEntity("cover.porch", "closed", mapOf("device_class" to "door")), CcEntity("cover.blind", "open", mapOf("device_class" to "blind")),
      CcEntity("switch.relay", "off", mapOf("friendly_name" to "Garage door")), CcEntity("switch.lamp", "on", mapOf("friendly_name" to "Lamp")),
      CcEntity("group.lamps", "on", mapOf("entity_id" to listOf("light.a", "light.b"))),
      CcEntity("group.doors", "on", mapOf("entity_id" to listOf("light.a", "lock.front")))).associateBy { it.id }

  private fun scene(vararg members: String, name: String = "Quiet") =
      CcEntity("scene.x", "x", mapOf("friendly_name" to name, "entity_id" to members.toList()))
  private fun script(name: String) = CcEntity("script.x", "off", mapOf("friendly_name" to name))

  /** What the send gate says without and with a yes, for a scene that was let through before. */
  private fun gate(e: CcEntity, s: ControlCenterConfig.Settings = kids) =
      listOf(false, true).map { CcPolicy.refusal(e, CcCalls.run(e), s, confirmed = it, entities = entities) { setOf(e.id, CcPolicy.sceneYes(e)) } }
  private fun voice(e: CcEntity, s: ControlCenterConfig.Settings = kids) =
      CcHomeRoute.split(listOf(CcHomeItem(e, CcCalls.run(e), null)), s, entities) { setOf(e.id, CcPolicy.sceneYes(e)) }

  private val refused = List<String?>(2) { "Not available in kids mode" }
  private val asks = listOf("needs confirm first", null)
  private val runs = listOf<String?>(null, null)

  private val doors = listOf("lock.front", "cover.garage", "cover.porch", "cover.nobody_knows", "valve.main",
      "alarm_control_panel.home", "switch.relay", "group.doors", "group.nobody_knows").map { scene("light.a", it) } +
      scene("light.a", name = "Unlock all") + script("Unlock all") + script("Garage") + script("Away") +
      script("Front door") + script("Open the gate") + CcEntity("script.front_door", "off", mapOf("friendly_name" to "Hello"))

  @Test fun aYesInKidsModeOpensNoDoorThroughASceneOrScript() = doors.forEach {
    assertEquals("$it", refused, gate(it))
    assertTrue("$it", voice(it).refused.single().kids)
    assertEquals("$it outside kids mode", asks, gate(it, full))
    assertEquals("$it", 1, voice(it, full).confirm.size)
    assertEquals("$it: a paired phone keeps its question", asks, listOf(false, true).map { ticket ->
      CcPhonePolicy.refusal(it, CcCalls.run(it), kids, ticket, entities) { emptySet() }
    })
  }

  @Test fun aScriptNamedAfterADoorAsksEverywhereAndHomesCardAgrees() {
    val doors = listOf("Front door", "Front doors", "Front door light", "Garage door opener", "Water main", "Open Tor")
    val others = listOf("Doorbell", "Doorbell light", "Outdoor lights", "Good night", "Watering", "Movie")
    (doors.map { it to true } + others.map { it to false }).forEach { (name, door) ->
      assertEquals(name, if (door) asks else runs, gate(script(name), full))
      assertEquals(name, if (door) refused else runs, gate(script(name)))
      assertEquals(name, door, HaDashboardGuard.namesDoor(haDetail("script.x", state = "off", name = name)))
    }
  }

  /** A hub's own scene doesn't say what it moves, so its name is all there is. */
  @Test fun aSceneWithoutAListIsJudgedByItsNameLikeAScript() {
    val doors = listOf("Open front door", "Front doors", "Front door light", "Garage door opener", "Water main")
    val others = listOf("Doorbell", "Outdoor lights", "Good night", "Movie")
    (doors.map { it to true } + others.map { it to false }).forEach { (name, door) ->
      val bare = CcEntity("scene.x", "x", mapOf("friendly_name" to name))
      assertEquals(name, door, CcPolicy.sensitive(bare))
      assertEquals(name, if (door) asks else runs, gate(bare, full))
      assertEquals(name, if (door) refused else runs, gate(bare))
      assertEquals(name, if (door) 1 else 0, voice(bare, full).confirm.size)
    }
    assertEquals("by its id", refused, gate(CcEntity("scene.front_door", "x", mapOf("friendly_name" to "Hello"))))
    assertEquals("its lamps are known", runs, gate(scene("light.a", name = "Front door"), full))
  }

  @Test fun aSwitchNobodyHasReadIsRefusedInKidsMode() {
    for (id in listOf("switch.unread", "input_boolean.unread")) {
      assertEquals(id, refused, gate(scene("light.a", id)))
      assertTrue(id, voice(scene("light.a", id)).refused.single().kids)
      assertEquals("$id outside kids mode", runs, gate(scene("light.a", id), full))
    }
    assertEquals("a read one is judged by its name", runs, gate(scene("light.a", "switch.lamp")))
    assertEquals("a lamp nobody has read is still a lamp", runs, gate(scene("light.unread", "light.b")))
  }

  /** A helper off the plan is never subscribed; the registry list, loaded anyway, has its name. */
  @Test fun aHelperOffThePlanIsJudgedByTheNameTheRegistryListHas() {
    val rig = CcEngineRig { settings = kids }
    rig.engine.setVisible(true)
    rig.sched.runDue()
    rig.authenticate()
    rig.reply("config/floor_registry/list", CcEngineRig.FLOORS)
    rig.reply("config/area_registry/list", CcEngineRig.AREAS)
    rig.reply("config/device_registry/list", JSONArray())
    rig.reply("config/entity_registry/list", JSONArray("""[{"entity_id":"light.kitchen"},
      {"entity_id":"input_boolean.guests","name":null,"original_name":"Guests"},
      {"entity_id":"input_boolean.a","name":"Garage door","original_name":"Movie"},
      {"entity_id":"input_boolean.nameless","name":null,"original_name":null}]"""))
    assertFalse("no request for them", rig.ws.sent.any { it.optString("type").endsWith("get_entries") })
    rig.reply("frontend/get_user_data", JSONObject().put("value", JSONObject.NULL))
    rig.reply("subscribe_entities")
    rig.event("subscribe_entities", CcEngineRig.ENTITIES)
    rig.advance(CcEngine.FLUSH_MS)
    fun said(member: String, settings: ControlCenterConfig.Settings): String? {
      val run = scene("light.kitchen", member)
      return ccSendRefusal(rig.state.copy(settings = settings, entities = rig.state.entities + (run.id to run)), CcCalls.run(run),
          confirmed = false) { emptySet() }
    }
    assertEquals(null, rig.state.entity("input_boolean.guests"))
    assertEquals("harmless", null, said("input_boolean.guests", kids))
    assertEquals("a door", "Not available in kids mode", said("input_boolean.a", kids))
    assertEquals("a door", "needs confirm first", said("input_boolean.a", full))
    for (id in listOf("input_boolean.nameless", "input_boolean.gone")) assertEquals(id, "Not available in kids mode", said(id, kids))
  }

  @Test fun lampsAndBlindsStillRunInKidsMode() =
      listOf(scene("light.a", "light.b"), scene("light.a", "cover.blind", "switch.lamp"), script("Good night")).forEach {
        assertEquals("$it", runs, gate(it))
        assertEquals("$it", 1, voice(it).run.size)
      }

  @Test fun whatAParentLeftVisibleAsks() {
    listOf(scene("lock.front") to kids.copy(kidsHideLocks = false), scene("cover.garage") to kids.copy(kidsHideGarage = false),
        scene("cover.porch") to kids.copy(kidsHideGarage = false), scene("valve.main") to kids.copy(kidsHideValve = false),
        scene("alarm_control_panel.home") to kids.copy(kidsHideSecurity = false),
        script("Unlock all") to kids.copy(kidsHideLocks = false)).forEach { (e, s) ->
      assertEquals("$e", asks, gate(e, s))
      assertEquals("$e", 1, voice(e, s).confirm.size)
    }
    assertEquals("the garage is still hidden", refused, gate(scene("lock.front", "cover.garage"), kids.copy(kidsHideLocks = false)))
    assertEquals("a group of lamps goes on asking", asks, gate(scene("group.lamps")))
  }

  @Test fun somethingNobodyKnowsTakesNoYesInKidsMode() {
    val gone = CcCall("lock", "unlock", "lock.gone")
    assertEquals("unknown lock entity", CcPolicy.refusal(null, gone, kids, confirmed = true) { emptySet() })
    assertEquals(null, CcPolicy.refusal(null, gone, full, confirmed = true) { emptySet() })
  }

  @Test fun theEngineSendsNothingAndSaysSo() {
    val r = CcEngineRig { settings = kids }.apply {
      connectLive(entities = JSONObject(CcEngineRig.ENTITIES.toString()).also { it.getJSONObject("a").put("scene.home", JSONObject()
          .put("s", "unknown").put("a", JSONObject().put("friendly_name", "Home").put("entity_id", JSONArray(listOf("lock.front"))))) })
    }
    val sent = r.ws.sent.size
    for (yes in listOf(false, true)) assertFalse(r.engine.runScene(r.state.entity("scene.home")!!, confirmed = yes))
    r.sched.runDue()
    assertEquals(sent, r.ws.sent.size)
    assertEquals("Not available in kids mode", r.state.toast?.text)
    assertEquals(emptySet<String>(), r.host.scenes)
  }

  @Test fun aYesToABigSceneIsRememberedOutsideKidsModeOnly() = listOf(kids, full).forEach { s ->
    val r = CcEngineRig { settings = s }.apply {
      connectLive(entities = JSONObject(CcEngineRig.ENTITIES.toString()).also { it.getJSONObject("a").put("scene.evening", JSONObject()
          .put("s", "unknown").put("a", JSONObject().put("friendly_name", "Evening").put("entity_id", JSONArray(List(8) { n -> "light.l$n" })))) })
    }
    assertTrue(r.engine.runScene(r.state.entity("scene.evening")!!, confirmed = true))
    assertEquals(if (s.kids) emptySet<String>() else setOf("scene.evening"), r.host.scenes)
  }
}
