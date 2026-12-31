/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [CcPolicy.plainOpening]: a door, lock or the water main behind a plain switch, helper or button is treated as the real one. */
class ControlCenterPlainOpeningTest {
  private val asks = ControlCenterConfig.Settings()
  private val kids = asks.copy(portalMode = ControlCenterConfig.MODE_KIDS)

  private fun e(id: String, name: String? = null, cls: String? = null, members: List<String>? = null, state: String = "off") =
      CcEntity(id, state, mapOf("friendly_name" to name, "device_class" to cls, "entity_id" to members))

  private val doors = listOf(e("switch.a", "Garage door"), e("switch.b", "Garage"), e("switch.c", "Garagentor"), e("switch.d", "Side gates"),
      e("input_boolean.e", "Gate"), e("switch.garage_door", "Relay 1"), e("switch.f", "Big", cls = "garage"), e("switch.g", "Garage opener plug"),
      e("switch.garage_light", "Garage door"), e("switch.h", "Garage door blind"), e("switch.back_door"), e("switch.garage_relay", "Relay 2"))
  private val locks = listOf(e("switch.a", "Front door lock"), e("input_boolean.b", "Unlock"), e("switch.front_lock", "Relay 3"))
  private val water = listOf(e("switch.relay_7", "Water main"), e("switch.x", "Main water valve"), e("switch.y", "Water mains"),
      e("switch.water_main", "Kitchen light"), e("switch.laundry_valve"), e("input_boolean.z", "Water main"))
  private val harmless = listOf("Garage light", "Front door light", "Door chime", "Water heater", "Garden watering", "Dishwasher",
      "Garagenlicht", "Garagenbeleuchtung", "Garage door LEDs", "Main water heater", "Water maintenance", "Child lock", "Clock", "Navigate", "Outdoor socket",
      "Garage freezer", "Garage plug", "Front door camera", "Front door bell", "Radiator valve", "Patio door curtain", "Alarm", "Away", "Lamp")
      .map { e("switch.relay", it) } +
      listOf(e("switch.garage_light", "Garage"), e("switch.garage_door", "Light"), e("switch.front_door_light"), e("input_boolean.valve_mode"),
          e("button.front_door_cam_take_snapshot"), e("button.a", "Front door", cls = "identify"))

  private fun calls(e: CcEntity) =
      if (e.domain == "button") listOf(CcCall("button", "press", e.id)) else listOf(CcCalls.power(e, true), CcCalls.power(e, false))

  private fun refusal(e: CcEntity, call: CcCall, s: ControlCenterConfig.Settings = asks, confirmed: Boolean = false) =
      ccSendRefusal(CcUiState(settings = s, entities = mapOf(e.id to e)), call, confirmed) { emptySet() }

  private fun behaves(all: List<CcEntity>, kind: CcKind, ask: CcPolicy.Ask, off: ControlCenterConfig.Settings) = all.forEach { e ->
    val what = "${e.id} ${e.name}"
    assertEquals(what, kind, CcPolicy.plainOpening(e))
    calls(e).forEach {
      assertEquals(what, ask, CcPolicy.ask(e, it, asks))
      assertEquals(what, CcPolicy.Ask.NONE, CcPolicy.ask(e, it, off))
      assertNotNull(what, refusal(e, it))
      assertNull(what, refusal(e, it, confirmed = true))
      assertEquals(what, "hidden on this Portal", refusal(e, it, kids, confirmed = true))
      assertNull(what, CcCalls.undo(e, it))
    }
    assertTrue(what, CcLastKnown.critical(e))
    val scene = CcEntity("scene.quiet", "x", mapOf("friendly_name" to "Quiet", "entity_id" to listOf(e.id)))
    assertEquals(what, CcPolicy.Ask.CONFIRM, CcPolicy.ask(scene, CcCalls.run(scene), asks, setOf(scene.id), mapOf(e.id to e)))
  }

  @Test fun aDoorBehindASwitchIsTheGarage() =
      behaves(doors, CcKind.GARAGE, CcPolicy.Ask.CAMERA_CONFIRM, asks.copy(askGarage = false))

  @Test fun aLockBehindASwitchIsTheLock() = behaves(locks, CcKind.LOCK, CcPolicy.Ask.CONFIRM, asks.copy(askUnlock = false))

  @Test fun theWaterMainIsKnownByItsNameToo() {
    behaves(water, CcKind.VALVE, CcPolicy.Ask.CONFIRM, asks.copy(askValve = false))
    assertEquals(water, CcSecurity.valves(water + harmless))
    assertEquals(CcHomeWhat.VALVE, CcHomeCommand.kindOf(water.first()))
  }

  @Test fun aButtonAsksLikeTheDoorItOpens() = listOf("button", "input_button").forEach {
    val e = e("$it.relay", "Garage door", state = "unknown")
    assertEquals(CcPolicy.Ask.CAMERA_CONFIRM, CcPolicy.ask(e, CcCall(it, "press", e.id), asks))
    assertTrue(CcPolicy.hidden(e, kids))
  }

  @Test fun harmlessThingsStayOneTap() = harmless.forEach { e ->
    val what = "${e.id} ${e.name}"
    assertNull(what, CcPolicy.plainOpening(e))
    calls(e).forEach {
      assertEquals(what, CcPolicy.Ask.NONE, CcPolicy.ask(e, it, asks))
      assertNull(what, refusal(e, it))
      assertNull(what, refusal(e, it, kids))
      if (e.domain != "button") assertNotNull(what, CcCalls.undo(e, it))
    }
    val scene = CcEntity("scene.quiet", "x", mapOf("friendly_name" to "Quiet", "entity_id" to listOf(e.id)))
    assertEquals(what, CcPolicy.Ask.NONE, CcPolicy.ask(scene, CcCalls.run(scene), asks, setOf(scene.id), mapOf(e.id to e)))
  }

  @Test fun aCamerasModesAreNoDoorButDontHideOne() {
    listOf(e("switch.a", "Front door detect"), e("switch.a", "Front door privacy mode"), e("switch.a", "Front door HDR"),
        e("switch.a", "Front door night vision"), e("switch.a", "Garage door detect"), e("switch.a", "Garage HDR"),
        e("switch.front_door_hdr"), e("switch.front_door_night_vision", "Night vision")).forEach {
      assertNull("${it.id} ${it.name}", CcPolicy.plainOpening(it))
      assertEquals(it.name, CcPolicy.Ask.NONE, CcPolicy.ask(it, CcCalls.power(it, true), asks))
    }
    listOf(e("switch.a", "Garage door opener HDR"), e("switch.a", "Garage door detect relay"), e("switch.a", "Garage door night mode"),
        e("switch.a", "Front door privacy"), e("switch.garage_door", "HDR"), e("switch.garage_door", "Detect"),
        e("switch.front_door_hdr", "Garage door"), e("switch.a", "Open garage door privacy mode")).forEach {
      assertEquals("${it.id} ${it.name}", CcKind.GARAGE, CcPolicy.plainOpening(it))
    }
    assertEquals(CcKind.LOCK, CcPolicy.plainOpening(e("switch.a", "Front door lock privacy mode")))
    assertEquals(CcKind.VALVE, CcPolicy.plainOpening(e("switch.a", "Water main detect")))
  }

  @Test fun voiceRefusesAGroupWithADoorAtOnceInKidsMode() {
    val door = e("switch.a", "Garage door")
    val all = e("switch.all", "All", members = listOf(door.id))
    val item = CcHomeItem(all, CcCalls.power(all, true), null)
    val r = CcHomeRoute.split(listOf(item), kids, listOf(door, all).associateBy { it.id }) { emptySet() }
    assertEquals(listOf(item), r.refused.map { it.item })
    assertTrue(r.confirm.isEmpty())
  }

  @Test fun aGroupIsWhatIsInsideIt() {
    val door = e("switch.a", "Garage door")
    val lamp = e("switch.b", "Lamp")
    val inner = e("switch.inner", "Inner", members = listOf(door.id, "switch.all"))
    val all = e("switch.all", "All", members = listOf(lamp.id, inner.id))
    val known = listOf(door, lamp, inner, all).associateBy { it.id }
    val call = CcCalls.power(all, true)
    assertEquals(CcPolicy.Ask.CAMERA_CONFIRM, CcPolicy.ask(all, call, asks, entities = known))
    assertNull(CcCalls.undo(all, call, known))
    assertEquals("hidden on this Portal", CcPolicy.refusal(all, call, kids, true, known) { emptySet() })
    val lamps = all.copy(attrs = all.attrs + ("entity_id" to listOf(lamp.id)))
    assertEquals(CcPolicy.Ask.NONE, CcPolicy.ask(lamps, call, asks, entities = known))
    assertNotNull(CcCalls.undo(lamps, call, known))
  }

  @Test fun aDoorNobodyKnowsIsNotSentUnasked() {
    val s = CcUiState(settings = asks)
    assertNotNull(ccSendRefusal(s, CcCall("switch", "turn_on", "switch.garage_door"), false) { emptySet() })
    assertNull(ccSendRefusal(s, CcCall("switch", "turn_on", "switch.lamp"), false) { emptySet() })
  }

  @Test fun theQuestionNamesTheSwitchAndWhatItDrives() {
    val door = doors.first()
    val words = CcModalLogic.openingWords(door, CcCalls.power(door, true), camera = false)
    assertEquals("Turn on Garage door?", words.title)
    assertEquals("Turn on", words.confirm)
    assertEquals("It opens or closes a door. Check the doorway is clear.", words.body)
    fun phone(e: CcEntity, on: Boolean) = CcPhonePolicy.prompt(e, CcCalls.power(e, on), CcPolicy.Ask.CONFIRM, "Y")
    assertEquals(Triple("Turn off Water main?", "It controls the water.", "Turn off"), phone(water.first(), false))
    assertEquals("Turn on Front door lock?", phone(locks.first(), true).first)
    fun voice(e: CcEntity, on: Boolean) = CcHomeRoute.asking(CcHomeItem(e, CcCalls.power(e, on), null))
    assertEquals("Turning on the garage door", voice(door, true))
    assertEquals("Shutting off the water", voice(water.first(), false))
    assertFalse("the garage camera doesn't show the back door", CcSheetLogic.garageCameraFits(e("switch.back_door")))
    assertTrue(CcSheetLogic.garageCameraFits(door))
  }
}
