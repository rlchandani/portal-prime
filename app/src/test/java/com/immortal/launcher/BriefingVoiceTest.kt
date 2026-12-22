/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** The briefing's reading ends the moment it may no longer be heard, and is not picked up again. */
class BriefingVoiceTest {
  private var guests = false
  private val heard = mutableListOf<String>()
  private var playing: String? = null
  private val voice = BriefingVoice({ guests }) { text -> heard += text; playing = text; { playing = null } }

  private fun guestMode(on: Boolean) { guests = on; voice.guestModeChanged() }

  @Test fun guestModeTurningOnStopsTheReadingAndItNeverRestarts() {
    voice.start("Dentist at 9", builtForGuests = false, personId = null)
    assertEquals("Dentist at 9", playing)
    guestMode(true)
    assertEquals(null, playing)
    guestMode(false)
    voice.start("Dentist at 9", builtForGuests = false, personId = null)
    assertEquals(listOf("Dentist at 9"), heard)
  }

  @Test fun aTextBuiltBeforeGuestModeTurnedOnIsNeverRead() {
    guests = true
    voice.start("Dentist at 9", builtForGuests = false, personId = null)
    assertEquals(emptyList<String>(), heard)
  }

  @Test fun guestsHearTheFilteredBriefingButNothingPersonalFollowsWhenTheyGo() {
    guestMode(true)
    voice.start("It's 12 degrees", builtForGuests = true, personId = null)
    guestMode(false)
    assertEquals("the filtered reading may finish", "It's 12 degrees", playing)
    voice.start("Dentist at 9", builtForGuests = false, personId = "maya")
    voice.start("stale filtered text", builtForGuests = true, personId = null)
    assertEquals(listOf("It's 12 degrees"), heard)
  }

  @Test fun guestsLeavingBeforeAnythingWasReadLeaveItSilent() {
    guestMode(true); guestMode(false)
    voice.start("Dentist at 9", builtForGuests = false, personId = null)
    assertEquals(emptyList<String>(), heard)
  }

  @Test fun aPersonalReadingEndsWhenTheirHomeNoLongerShows() {
    voice.start("Maya, call the bank", builtForGuests = false, personId = "maya")
    voice.showing("maya")
    assertEquals("Maya, call the bank", playing)
    voice.showing(null)
    assertEquals(null, playing)
    voice.start("Dentist at 9", builtForGuests = false, personId = null)
    voice.showing(null)
    assertEquals("Dentist at 9", playing)
  }
}
