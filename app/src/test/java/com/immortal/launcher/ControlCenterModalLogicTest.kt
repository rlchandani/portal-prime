/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlCenterModalLogicTest {
  private fun e(id: String, state: String, vararg attrs: Pair<String, Any?>) = CcEntity(id, state, mapOf(*attrs))

  private val entities = listOf(
      e("light.a", "on"), e("light.b", "off"), e("light.c", "on"),
      e("cover.blinds", "open"), e("lock.front", "locked"), e("media_player.tv", "playing"),
      e("cover.garage_door", "open", "device_class" to "garage", "friendly_name" to "Garage door"),
      e("binary_sensor.office_window", "on", "device_class" to "window", "friendly_name" to "Office window"),
      e("lock.back", "unlocked", "friendly_name" to "Back door"),
      e("binary_sensor.front_door", "off", "device_class" to "door"),
  ).associateBy { it.id }

  @Test fun sceneLinesGroupMembersByKind() {
    val lines = CcModalLogic.sceneLines(listOf("light.a", "light.b", "light.c", "cover.blinds", "lock.front", "media_player.tv", "input_boolean.x"), entities)
    assertEquals(listOf("Sets 3 lights", "Sets 1 TV or speaker", "Sets 1 blind", "Sets 1 lock", "Sets 1 other device"), lines.map { it.text })
    assertEquals("bulb", lines.first().icon)
    assertTrue(CcModalLogic.sceneLines(emptyList(), entities).isEmpty())
  }

  @Test fun roomsLineJoinsNamesAndShortensLongLists() {
    val rooms = (1..5).map { CcRoom("r$it", "Room $it", CcRect(0, 0, 1, 1)) }
    val plan = CcPlan(listOf(CcFloor("g", "G", rooms)))
    assertEquals("Room 1", CcModalLogic.roomsLine(plan, listOf("r1")))
    assertEquals("Room 1, Room 2 and Room 3", CcModalLogic.roomsLine(plan, listOf("r1", "r2", "r3")))
    assertEquals("Room 1, Room 2, Room 3 and 2 more", CcModalLogic.roomsLine(plan, rooms.map { it.id }))
    assertNull(CcModalLogic.roomsLine(null, listOf("r1")))
  }

  @Test fun openThingsPutTheGarageFirst() {
    val open = CcModalLogic.openThings(entities)
    assertEquals(listOf("cover.garage_door", "lock.back", "binary_sensor.office_window"), open.map { it.id })
    assertEquals("Garage door is open", CcModalLogic.openLine(open[0]).text)
    assertEquals("Back door is unlocked", CcModalLogic.openLine(open[1]).text)
    assertEquals("window", CcModalLogic.openLine(open[2]).icon)
    assertEquals("door", CcModalLogic.openLine(e("binary_sensor.d", "on", "device_class" to "door")).icon)
  }

  private fun openUnderScene(vararg members: String, groups: List<CcEntity> = emptyList()) = CcModalLogic.sceneOpenLines(
      e("scene.quiet", "x", "entity_id" to members.toList()), entities + groups.associateBy { it.id }).map { it.text }

  private val garageUnpromised = listOf("Garage door is open", "Back door is unlocked — a scene won't close it",
      "Office window is open — a scene won't close it")

  @Test fun whatTheSceneLeavesAloneStaysOpen() = assertEquals(
      listOf("Garage door is open — a scene won't close it", "Back door is unlocked — a scene won't close it",
          "Office window is open — a scene won't close it"), openUnderScene("light.a", "cover.blinds", "light.gone"))

  @Test fun aMemberOfTheSceneGetsNoPromise() =
      assertEquals(garageUnpromised, openUnderScene("light.a", "cover.garage_door"))

  @Test fun aMemberThroughAGroupGetsNoPromiseEither() {
    val covers = e("cover.all", "open", "entity_id" to listOf("cover.blinds", "cover.garage_door"))
    assertEquals(garageUnpromised, openUnderScene("cover.all", groups = listOf(covers)))
    // Groups in groups, also ones that hold each other.
    val outer = e("group.outer", "on", "entity_id" to listOf("light.a", "group.inner"))
    val inner = e("group.inner", "on", "entity_id" to listOf("group.outer", "cover.garage_door"))
    assertEquals(garageUnpromised, openUnderScene("group.outer", groups = listOf(outer, inner)))
  }

  @Test fun aDoorsOwnSensorGetsNoPromiseWhileTheSceneMovesADoor() {
    val sensors = listOf(e("binary_sensor.porch", "on", "device_class" to "door", "friendly_name" to "Porch"),
        e("binary_sensor.gate", "on", "device_class" to "garage_door", "friendly_name" to "Gate"))
    val promise = " — a scene won't close it"
    fun promised(member: CcEntity) = openUnderScene(member.id, groups = sensors + member).filter { it.endsWith(promise) }
        .map { it.removeSuffix(promise) }.toSet()
    val covers = setOf("Garage door is open", "Back door is unlocked")
    val window = "Office window is open"
    val all = covers + window + setOf("Porch is open", "Gate is open")
    assertEquals(all, promised(e("light.x", "on")))
    assertEquals(all, promised(e("cover.x", "open", "device_class" to "blind")))
    assertEquals("locking closes no door", all, promised(e("lock.x", "locked")))
    assertEquals(covers + window, promised(e("cover.x", "open", "device_class" to "door")))
    assertEquals("a switch may drive any of them", setOf(window), promised(e("switch.x", "on", "friendly_name" to "Garage door")))
    assertEquals(all - window, promised(e("cover.x", "open", "device_class" to "window")))
    assertEquals("nobody says what it is", covers, promised(e("cover.x", "open")))
    assertEquals(all - window, promised(e("switch.x", "on", "friendly_name" to "Office window")))
    assertEquals("a script can do anything", emptySet<String>(), promised(e("script.x", "off")))
  }

  @Test fun withoutTheWholeMemberListNothingIsPromised() {
    val plain = listOf("Garage door is open", "Back door is unlocked", "Office window is open")
    assertEquals("no list", plain, openUnderScene())
    assertEquals("an unknown group", plain, openUnderScene("light.a", "group.downstairs"))
    assertEquals("a group without its list", plain, openUnderScene("group.x", groups = listOf(e("group.x", "on"))))
    assertEquals("a cover that may be a group", plain, openUnderScene("light.a", "cover.hidden"))
  }

  @Test fun onlyMovingCoversCanBeClosedForYou() {
    assertTrue(CcModalLogic.closable(entities.getValue("cover.garage_door")))
    assertFalse(CcModalLogic.closable(e("cover.garage_door", "closing", "device_class" to "garage")))
    assertFalse(CcModalLogic.closable(e("binary_sensor.garage", "on", "device_class" to "garage_door")))
  }

  @Test fun labels() {
    assertEquals("Away", CcModalLogic.modeName(CcAlarmMode.AWAY))
    assertEquals("Everything is closed and locked.", CcModalLogic.openCountLine(0))
    assertEquals("1 thing is open:", CcModalLogic.openCountLine(1))
    assertEquals("3 things are open:", CcModalLogic.openCountLine(3))
  }

  @Test fun confirmTitlesKeepTheDeviceNameAsHomeAssistantGivesIt() {
    val lock = e("lock.stargate", "locked", "friendly_name" to "Stargate Lock")
    assertEquals("Unlock Stargate Lock?", CcModalLogic.confirmTitle(lock, CcCalls.unlock(lock)))
    val script = e("script.goodnight", "off", "friendly_name" to "Goodnight Routine")
    assertEquals("Run Goodnight Routine?", CcModalLogic.confirmTitle(script, CcCalls.run(script)))
    val valve = e("valve.main_water", "open", "friendly_name" to "Main Water")
    assertEquals("Shut off the water?", CcModalLogic.confirmTitle(valve, CcCalls.valveClose(valve)))
    assertEquals("Turn the water back on?", CcModalLogic.confirmTitle(valve, CcCalls.valveOpen(valve)))
  }
}
