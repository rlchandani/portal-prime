/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [HomeRoomMatch]: how room names and what the household said are folded to the same tokens. */
class HomeRoomMatchTest {
  private fun said(text: String) = HomeRoomMatch.requestTokens(CcHomeCommand.normalize(text))

  @Test fun tokensDropGenericWordsAndFoldBathroomSynonyms() {
    assertEquals(listOf("guest", "bath"), HomeRoomMatch.tokens("Guest Bathroom"))
    assertEquals(listOf("guest", "bath"), HomeRoomMatch.tokens("Guest Bath"))
    assertEquals(listOf("bath", "guest"), HomeRoomMatch.tokens("Bathroom (Guest)"))
    assertEquals(listOf("master", "bath"), HomeRoomMatch.tokens("Master Bath"))
    assertEquals(listOf("living"), HomeRoomMatch.tokens("Living Room"))
    assertEquals(listOf("living"), HomeRoomMatch.tokens("Living Area"))
    assertEquals(listOf("kitchen"), HomeRoomMatch.tokens("Kitchen"))
    assertEquals(emptyList<String>(), HomeRoomMatch.tokens("Room"))
    assertEquals(emptyList<String>(), HomeRoomMatch.tokens("The Area"))
  }

  @Test fun washroomRestroomPowderRoomAllFoldToBath() {
    for (word in listOf("washroom", "restroom", "lavatory", "the loo", "the toilet", "powder room", "rest room")) {
      assertTrue(word, "bath" in said("turn off the $word lights"))
    }
  }

  @Test fun everyRoomTokenMustBePresentForAMatch() {
    val guestBath = HomeRoomMatch.tokens("Guest Bath")
    assertTrue(HomeRoomMatch.matches(guestBath, said("turn off the guest bathroom lights")))
    assertTrue(HomeRoomMatch.matches(guestBath, said("lights in the guest washroom")))
    // Just "bathroom" doesn't name the guest one — a token (guest) is missing.
    assertFalse(HomeRoomMatch.matches(guestBath, said("turn off the bathroom lights")))
    // A bare "Bathroom" area is named by "bathroom".
    assertTrue(HomeRoomMatch.matches(HomeRoomMatch.tokens("Bathroom"), said("turn off the bathroom lights")))
  }

  @Test fun anAllGenericNameNeverMatches() {
    assertFalse(HomeRoomMatch.matches(HomeRoomMatch.tokens("Room"), said("turn off the room lights")))
  }
}
