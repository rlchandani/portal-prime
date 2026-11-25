/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [CcHomeCommand] room matching for the live "turn off the guest bathroom lights" bug: Home Assistant
 * areas are matched forgivingly (tokens + bathroom synonyms), two same-named rooms ask which, and a
 * miss names the rooms Jarvis does know.
 */
class ControlCenterJarvisRoomMatchTest {
  private fun e(id: String, state: String, name: String) = CcEntity(id, state, mapOf("friendly_name" to name))

  private fun stateOf(areas: List<Pair<String, String>>, lights: Map<String, String>): CcUiState {
    val entities = lights.keys.mapIndexed { i, id -> e(id, "on", "Ceiling $i") }
    return CcUiState(entities = entities.associateBy { it.id }, plan = null,
        registry = CcRegistry(areas = areas.map { CcHaArea(it.first, it.second, null) }, entityArea = lights))
  }

  private fun resolve(text: String, s: CcUiState) = CcHomeCommand.resolve(s, CcHomeRequest(text))
  private fun act(text: String, s: CcUiState) = resolve(text, s) as CcHomeIntent.Act
  private fun unclear(text: String, s: CcUiState) = (resolve(text, s) as CcHomeIntent.Unclear).reply

  private val twoBaths = stateOf(
      areas = listOf("guest_bath" to "Guest Bath", "master_bath" to "Master Bath", "kitchen" to "Kitchen"),
      lights = mapOf("light.guest_bath" to "guest_bath", "light.master_bath" to "master_bath", "light.kitchen" to "kitchen"))

  @Test fun guestBathroomLightsReachesTheGuestBathArea() {
    val a = act("turn off the guest bathroom lights", twoBaths)
    assertEquals(listOf("light.guest_bath"), a.items.map { it.entity.id })
    assertEquals(listOf("guest_bath"), a.roomIds)
    assertEquals("the guest bath", a.place)
  }

  @Test fun bathroomSynonymsAndWordOrderStillMatch() {
    assertEquals(listOf("light.guest_bath"), act("turn off the lights in the guest washroom", twoBaths).items.map { it.entity.id })
    val reversed = stateOf(areas = listOf("gb" to "Bathroom (Guest)"), lights = mapOf("light.gb" to "gb"))
    assertEquals(listOf("light.gb"), act("turn off the guest bathroom lights", reversed).items.map { it.entity.id })
  }

  @Test fun aBareBathroomWordMatchesTheOneBathroom() {
    val one = stateOf(areas = listOf("bath" to "Bathroom", "kitchen" to "Kitchen"),
        lights = mapOf("light.bath" to "bath", "light.kitchen" to "kitchen"))
    assertEquals(listOf("light.bath"), act("turn off the bathroom lights", one).items.map { it.entity.id })
  }

  @Test fun twoBathroomsWithTheSameNameAskWhichOne() {
    val ambiguous = stateOf(areas = listOf("a" to "Bathroom", "b" to "Washroom"),
        lights = mapOf("light.a" to "a", "light.b" to "b"))
    assertEquals("There's more than one: Bathroom and Washroom. Which one?", unclear("turn off the bathroom lights", ambiguous))
  }

  @Test fun aMissNamesTheRoomsJarvisKnowsClosestFirst() {
    val reply = unclear("turn off the sunroom lights", twoBaths)
    assertTrue(reply, reply.startsWith("Which room? I know "))
    assertTrue(reply, reply.contains("Guest Bath"))
  }

  @Test fun sayingBathroomWithTwoQualifiedBathsNamesBothBaths() {
    // Neither "Guest Bath" nor "Master Bath" is named by "bathroom" alone, so Jarvis lists them.
    val reply = unclear("turn off the bathroom lights", twoBaths)
    assertTrue(reply, reply.startsWith("Which room? I know Guest Bath, Master Bath"))
  }
}
