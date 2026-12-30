/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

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
      cover("a", null, "Garagentor"), cover("side_gate", null, "Side"), cover("b", "", "Garage"))
  private val oneTap = listOf("blind", "shade", "curtain", "shutter", "window", "awning", "damper")
      .map { cover("garage_$it", it, "Garage $it") } + cover("navigate", null, "Navigate") + cover("living", null, "Living room")

  private fun state(vararg es: CcEntity, s: ControlCenterConfig.Settings = asks) =
      CcUiState(settings = s, entities = es.associateBy { it.id })

  private fun scene(vararg members: CcEntity) =
      CcEntity("scene.quiet", "x", mapOf("friendly_name" to "Quiet", "entity_id" to members.map { it.id }))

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
    val run = scene(e)
    assertEquals(e.name, CcPolicy.Ask.NONE, CcPolicy.ask(run, CcCalls.run(run), asks, entities = mapOf(e.id to e)))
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

  @Test fun aMemberMissingFromTheMapIsLookedUpInTheRegistryElseItAsks() {
    val blind = cover("blind", "blind", "Blind")
    fun refused(member: String, classes: Map<String, String>): String? {
      val run = CcEntity("scene.quiet", "x", mapOf("friendly_name" to "Quiet", "entity_id" to listOf("light.a", member)))
      return ccSendRefusal(state(run).copy(registry = CcRegistry(entityClass = classes)), CcCalls.run(run), confirmed = false) { emptySet() }
    }
    val asked = "needs confirm first"
    assertEquals("a hidden door", asked, refused(door.id, mapOf(door.id to "door")))
    assertEquals("nobody knows it", asked, refused(door.id, emptyMap()))
    assertEquals(asked, refused("group.downstairs", emptyMap()))
    assertNull("a hidden blind", refused(blind.id, mapOf(blind.id to "blind")))
    assertNull("no cover", refused("light.b", emptyMap()))
  }

  @Test fun theScenePreviewCallsItADoorAndSaysItAsksEveryTime() {
    val blind = cover("blind", "blind", "Blind")
    val all = listOf(door, blind).associateBy { it.id }
    assertEquals(listOf("Sets 1 blind", "Sets 1 door"), CcModalLogic.sceneLines(listOf(door.id, blind.id), all).map { it.text })
    assertTrue(CcModalLogic.sceneBody(scene(door), all).endsWith("asks every time."))
    assertTrue(CcModalLogic.sceneBody(scene(blind), all).endsWith("one tap, with Undo."))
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
