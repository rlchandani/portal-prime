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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [CcPolicy.houseOpening]: a motor-driven house door is treated as the garage on every surface, a blind on none. */
class ControlCenterHouseOpeningTest {
  private val asks = ControlCenterConfig.Settings()
  private val kids = asks.copy(portalMode = ControlCenterConfig.MODE_KIDS)

  private fun cover(id: String, cls: String?, name: String, state: String = "closed") =
      CcEntity("cover.$id", state, mapOf("device_class" to cls, "friendly_name" to name))

  private val door = cover("back", "door", "Back door")
  private val openings = listOf(door, cover("big", "garage", "Big"), cover("drive", "gate", "Drive"),
      cover("a", null, "Garagentor"), cover("side_gate", null, "Side"), cover("b", "", "Garage"),
      cover("s", null, "Garage door shutter"), cover("roller_shutter_3", null, "Garage door"), cover("garage_door", null, "Blind"),
      cover("garage", null, "Blind"), cover("blind", null, "Garage"), cover("t", null, "Garage shutter"),
      cover("u", null, "Garage roller blind"), cover("v", null, "Gate curtain"), cover("side_door", null, "Garage blind"))
  private val oneTap = listOf("blind", "shade", "curtain", "shutter", "window", "awning", "damper")
      .map { cover("garage_$it", it, "Garage $it") } + cover("navigate", null, "Navigate") + cover("living", null, "Living room") +
      cover("garage_window_blind", null, "Garage window blind") +
      listOf("Garage window blind", "Garage shades", "Garage curtains", "Garage awning").map { cover("x", null, it) }

  private fun state(vararg es: CcEntity, s: ControlCenterConfig.Settings = asks) =
      CcUiState(settings = s, entities = es.associateBy { it.id })

  private fun scene(vararg members: CcEntity) =
      CcEntity("scene.quiet", "x", mapOf("friendly_name" to "Quiet", "entity_id" to members.map { it.id }))

  private fun group(id: String, vararg members: String) = cover(id, null, id).let { it.copy(attrs = it.attrs + ("entity_id" to members.toList()) + ("current_position" to 0)) }

  @Test fun aCoverGroupWithADoorInItIsTreatedAsTheDoor() {
    val blind = cover("blind", "blind", "Blind")
    val direct = group("all", blind.id, door.id)
    val outer = group("outer", blind.id, direct.id, "cover.outer")
    val unread = group("odd", blind.id, "cover.x7")
    listOf(direct, outer, unread).forEach { g ->
      val s = state(g, direct, blind, door)
      val run = scene(g)
      listOf(CcCalls.coverOpen(g), CcCalls.coverClose(g), CcCalls.coverPosition(g, 40)).forEach {
        assertEquals("${g.name} ${it.service}", CcPolicy.Ask.CAMERA_CONFIRM, CcPolicy.ask(g, it, asks, entities = s.sceneMembers))
        assertEquals(g.name, CcPolicy.Ask.CAMERA_CONFIRM, CcPhonePolicy.ask(g, it, asks, s.sceneMembers) { emptySet() })
        assertEquals("needs camera_confirm first", ccSendRefusal(s, it, confirmed = false) { emptySet() })
        assertNull(ccSendRefusal(s, it, confirmed = true) { emptySet() })
        assertNull("no Undo", CcCalls.undo(g, it, s.sceneMembers))
      }
      assertEquals(CcPolicy.Ask.NONE, CcPolicy.ask(g, CcCalls.coverStop(g), asks, entities = s.sceneMembers))
      assertEquals(CcPolicy.Ask.NONE, CcPolicy.ask(g, CcCalls.coverOpen(g), asks.copy(askGarage = false), entities = s.sceneMembers))
      assertEquals(CcPolicy.Ask.CONFIRM, CcPolicy.ask(run, CcCalls.run(run), asks, setOf(run.id), s.sceneMembers))
      val item = CcHomeItem(g, CcCalls.coverOpen(g), null)
      assertEquals(listOf(item), CcHomeRoute.split(listOf(item), asks, s.sceneMembers) { emptySet() }.confirm)
      assertEquals(listOf(item), CcHomeRoute.split(listOf(item), kids, s.sceneMembers) { emptySet() }.refused.map { it.item })
      assertEquals("hidden on this Portal", ccSendRefusal(state(g, direct, blind, door, s = kids), item.call, confirmed = true) { emptySet() })
    }
    assertEquals("Close all?", CcPhonePolicy.prompt(direct, CcCalls.coverPosition(direct, 0), CcPolicy.Ask.CAMERA_CONFIRM, "Y").first)
  }

  @Test fun aCoverGroupOfBlindsStaysOneTap() {
    val blind = cover("blind", "blind", "Blind")
    val g = group("all", blind.id)
    val s = state(g, blind)
    val run = scene(g)
    assertEquals(CcPolicy.Ask.NONE, CcPolicy.ask(run, CcCalls.run(run), asks, setOf(run.id), s.sceneMembers))
    listOf(CcCalls.coverOpen(g), CcCalls.coverPosition(g, 40)).forEach {
      assertNull(ccSendRefusal(s, it, confirmed = false) { emptySet() })
      assertNull(ccSendRefusal(state(g, blind, s = kids), it, confirmed = false) { emptySet() })
      assertNotNull(CcCalls.undo(g, it, s.sceneMembers))
      val item = CcHomeItem(g, it, null)
      assertEquals(listOf(item), CcHomeRoute.split(listOf(item), asks, s.sceneMembers) { emptySet() }.run)
    }
  }

  @Test fun everyHouseOpeningAsksBeforeItMovesAndStopsAtOnce() {
    openings.forEach { e ->
      listOf(CcCalls.coverOpen(e), CcCalls.coverClose(e), CcCalls.coverPosition(e, 40)).forEach {
        assertEquals("${e.name} ${it.service}", CcPolicy.Ask.CAMERA_CONFIRM, CcPolicy.ask(e, it, asks))
        assertNotNull(e.name, ccSendRefusal(state(e), it, confirmed = false) { emptySet() })
        assertNull(e.name, ccSendRefusal(state(e), it, confirmed = true) { emptySet() })
      }
      assertEquals(e.name, CcPolicy.Ask.NONE, CcPolicy.ask(e, CcCalls.coverStop(e), asks))
    }
  }

  @Test fun theGarageSettingGovernsAllOfThem() = openings.forEach {
    assertEquals(it.name, CcPolicy.Ask.NONE, CcPolicy.ask(it, CcCalls.coverOpen(it), asks.copy(askGarage = false)))
  }

  @Test fun blindsShadesCurtainsShuttersAndWindowsStayOneTap() = oneTap.forEach { e ->
    assertFalse(e.name, CcPolicy.houseOpening(e))
    listOf(CcCalls.coverOpen(e), CcCalls.coverClose(e), CcCalls.coverPosition(e, 40)).forEach {
      assertEquals(e.name, CcPolicy.Ask.NONE, CcPolicy.ask(e, it, asks))
      assertNull(e.name, ccSendRefusal(state(e), it, confirmed = false) { emptySet() })
    }
    assertFalse(e.name, CcPolicy.hidden(e, kids))
    assertEquals(e.name, CcKind.COVER, CcPolicy.controlKind(e))
    val member = e.copy(id = "cover.x")
    val run = scene(member)
    // One that doesn't say what it is asks in a scene: [CcUnclearCoversTest].
    if (!CcUnclear.cover(member)) assertEquals(e.name, CcPolicy.Ask.NONE, CcPolicy.ask(run, CcCalls.run(run), asks, entities = mapOf(member.id to member)))
  }

  @Test fun onlyCoversAreHouseOpenings() {
    assertFalse(CcPolicy.houseOpening(CcEntity("binary_sensor.back", "on", mapOf("device_class" to "door"))))
    assertFalse(CcPolicy.houseOpening(CcEntity("light.garage", "on")))
  }

  @Test fun kidsModeHidesThemWithTheGarage() = openings.forEach {
    assertTrue(it.name, CcPolicy.hidden(it, kids))
    assertFalse(it.name, CcPolicy.hidden(it, kids.copy(kidsHideGarage = false)))
  }

  @Test fun closingTheCarsTrunkStaysOneTapThoughHomeAssistantCallsItADoor() {
    val trunk = cover("car_trunk", "door", "Trunk", "open")
    assertEquals(CcPolicy.Ask.NONE, CcPolicy.ask(trunk, CcTeslaCalls.cover(trunk, false, "Trunk"), asks))
    assertEquals(CcPolicy.Ask.CONFIRM, CcPolicy.ask(trunk, CcTeslaCalls.cover(trunk, true, "Trunk"), asks))
  }

  @Test fun aSceneThatMovesADoorAsksEveryTime() {
    val run = scene(door)
    val s = state(door, run)
    val seen = setOf(run.id)
    assertEquals(CcPolicy.Ask.CONFIRM, CcPolicy.ask(run, CcCalls.run(run), asks, seen, s.entities))
    assertEquals("needs confirm first", ccSendRefusal(s, CcCalls.run(run), confirmed = false) { seen })
    assertEquals(CcPolicy.Ask.CONFIRM, CcPhonePolicy.ask(run, CcCalls.run(run), asks, s.entities) { seen })
    assertEquals("needs confirm first", CcPhonePolicy.refusal(run, CcCalls.run(run), asks, false, s.entities) { seen })
    assertEquals("It changes locks, doors or the alarm.",
        CcPhonePolicy.prompt(run, CcCalls.run(run), CcPolicy.Ask.CONFIRM, "Y", s.entities).second)
    val item = CcHomeItem(run, CcCalls.run(run), null)
    assertEquals(listOf(item), CcHomeRoute.split(listOf(item), asks, s.entities) { seen }.confirm)
    assertTrue(CcRemoteSlices.scenesJson(s).getJSONObject(0).getBoolean("sensitive"))
  }

  /** The registry list has no classes, so the covers' are asked for: hidden ones too, which the subscription leaves out. */
  @Test fun aHiddenSceneMemberIsJudgedByTheClassHomeAssistantIsAskedFor() {
    val rig = CcEngineRig()
    rig.engine.setVisible(true)
    rig.sched.runDue()
    rig.authenticate()
    rig.reply("config/floor_registry/list", CcEngineRig.FLOORS)
    rig.reply("config/area_registry/list", CcEngineRig.AREAS)
    rig.reply("config/device_registry/list", JSONArray())
    rig.reply("config/entity_registry/list", JSONArray("""[{"entity_id":"light.kitchen"},
      {"entity_id":"cover.big","hidden_by":null},{"entity_id":"cover.blind","hidden_by":"user"},
      {"entity_id":"cover.back","hidden_by":"user"},{"entity_id":"cover.odd","hidden_by":"integration"}]"""))
    val asked = rig.ws.last("config/entity_registry/get_entries").getJSONArray("entity_ids")
    assertEquals(listOf("cover.back", "cover.big", "cover.blind", "cover.odd"), (0 until asked.length()).map { asked.getString(it) })
    rig.reply("config/entity_registry/get_entries", JSONObject("""{
      "cover.big":{"device_class":null,"original_device_class":"garage"},
      "cover.blind":{"device_class":null,"original_device_class":"blind"},
      "cover.back":{"device_class":"door","original_device_class":null},
      "cover.odd":{"device_class":null,"original_device_class":null}}"""))
    rig.reply("frontend/get_user_data", JSONObject().put("value", JSONObject.NULL))
    rig.reply("subscribe_entities")
    rig.event("subscribe_entities", CcEngineRig.ENTITIES)
    rig.advance(CcEngine.FLUSH_MS)

    fun refused(member: String): String? {
      val run = CcEntity("scene.quiet", "x", mapOf("friendly_name" to "Quiet", "entity_id" to listOf("light.kitchen", member)))
      val s = rig.state.copy(settings = asks, entities = rig.state.entities + (run.id to run))
      return ccSendRefusal(s, CcCalls.run(run), confirmed = false) { emptySet() }
    }
    assertNull("a hidden blind", refused("cover.blind"))
    assertEquals("a hidden door", "needs confirm first", refused("cover.back"))
    assertEquals("no class anywhere", "needs confirm first", refused("cover.odd"))
    assertEquals("not in the registry", "needs confirm first", refused("cover.gone"))
    assertEquals("a group", "needs confirm first", refused("group.downstairs"))
    assertNull("no cover", refused("light.b"))
    assertEquals("a garage left open can warn", setOf("cover.big"), CcInterest.background(rig.state.registry))
  }

  @Test fun aSceneWithACoverWhoseIdStartsWithGarageAlwaysAsks() {
    val blind = cover("garage_blind", "blind", "Blind")
    assertFalse(CcPolicy.houseOpening(blind))
    assertTrue(CcPolicy.sensitive(scene(blind), mapOf(blind.id to blind)))
  }

  @Test fun theScenePreviewCallsItADoorAndSaysItAsksEveryTime() {
    val blind = cover("blind", "blind", "Blind")
    val all = listOf(door, blind).associateBy { it.id }
    assertEquals(listOf("Sets 1 blind", "Sets 1 door"), CcModalLogic.sceneLines(listOf(door.id, blind.id), all).map { it.text })
    assertTrue(CcModalLogic.sceneBody(scene(door), all).endsWith("asks every time."))
    assertTrue(CcModalLogic.sceneBody(scene(blind), all).endsWith("one tap, with Undo."))
    assertEquals("Home Assistant doesn't say what it changes. It asks only once.", CcModalLogic.sceneBody(scene(), all))
  }

  @Test fun theQuestionNamesTheDoorAndTheGarageKeepsItsWords() {
    val open = CcModalLogic.openingWords(door, CcCalls.coverOpen(door), camera = false)
    assertEquals("Open Back door?", open.title)
    assertEquals("Open", open.confirm)
    assertFalse("no camera is promised", "camera" in open.body)
    val close = CcModalLogic.openingWords(door, CcCalls.coverClose(door), camera = true)
    assertEquals("Close Back door?", close.title)
    assertTrue(close.body.startsWith("Here's the camera."))
    val garage = cover("big", "garage", "Big")
    assertEquals("Open the garage door?", CcModalLogic.openingWords(garage, CcCalls.coverOpen(garage), true).title)
    assertEquals("Close garage", CcModalLogic.openingWords(garage, CcCalls.coverClose(garage), true).confirm)
    val gate = cover("drive", "gate", "Drive")
    assertEquals("Open Drive?", CcModalLogic.openingWords(gate, CcCalls.coverOpen(gate), true).title)
    assertEquals("Close", CcModalLogic.openingWords(gate, CcCalls.coverClose(gate), true).confirm)
    assertEquals("Open Back door?", CcPhonePolicy.prompt(door, CcCalls.coverOpen(door), CcPolicy.Ask.CAMERA_CONFIRM, "Y").first)
  }

  @Test fun theGarageCameraIsNotShownForAnotherDoor() {
    val cam = CcEntity("camera.garage", "idle")
    val garage = cover("big", "garage", "Big")
    val s = state(door, garage, cam)
    assertNull(CcSheetLogic.garageCamera(s, door))
    assertNull(CcRemoteSlices.cameraFor(s, door))
    assertEquals(cam.id, CcSheetLogic.garageCamera(s, garage))
    val porch = CcEntity("camera.porch", "idle")
    val room = CcRoom("hall", "Hall", CcRect(0, 0, 2, 2), devices = listOf(CcPlaced(door.id, 0f, 0f), CcPlaced(porch.id, 0f, 0f)))
    val placed = state(door, cam, porch).copy(plan = CcPlan(listOf(CcFloor("g", "G", listOf(room)))))
    assertEquals(porch.id, CcSheetLogic.garageCamera(placed, door))
    assertEquals(porch.id, CcRemoteSlices.cameraFor(placed, door))
  }

  @Test fun aRemoteCantSetAPositionNorAnUndoMoveItBack() {
    val blind = cover("blind", "blind", "Blind", "open")
    fun position(e: CcEntity) = CcRemoteActions.build(state(e), JSONObject(mapOf("entity" to e.id, "action" to "position", "value" to 50)))
    assertTrue(position(door) is CcRemoteIntent.Invalid)
    assertTrue(position(blind) is CcRemoteIntent.Call)
    assertNull(CcCalls.undo(door, CcCalls.coverOpen(door)))
    assertNotNull(CcCalls.undo(blind, CcCalls.coverClose(blind)))
  }

  @Test fun itIsNeverMovedFromALastKnownState() {
    assertTrue(CcLastKnown.critical(door))
    assertFalse(CcLastKnown.critical(cover("blind", "blind", "Blind")))
  }
}
