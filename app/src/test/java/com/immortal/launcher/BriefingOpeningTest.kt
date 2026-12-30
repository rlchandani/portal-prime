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

/** One opening of the briefing over several pages: a turned Portal builds the page again, and the voice goes on. */
class BriefingOpeningTest {
  private val household = BriefingAudience(guests = false, personId = null, privateShown = false)
  private val maya = BriefingAudience(guests = false, personId = "maya", privateShown = true)
  private var allowed = household
  private var clock = 5_000L
  private val heard = mutableListOf<String>()
  private var playing = 0

  private fun opening(openedAtMs: Long = clock, spoken: Boolean = false) = BriefingOpening(openedAtMs, spoken, { clock },
      { holdOver -> allowed.copy(privateShown = allowed.privateShown && !holdOver) }) { text ->
    heard += text
    playing++
    var on = true
    val silence: () -> Unit = { if (on) { on = false; playing-- } }
    silence
  }

  @Test fun turningGoesOnAndNothingIsReadTwice() {
    val opening = opening()
    opening.readOnce("Good morning", household)
    repeat(3) {
      opening.pageStopped(turning = true)
      opening.recheck() // the new page looks at once
      opening.readOnce("Good morning, once more", household)
      assertEquals(1, playing)
    }
    assertEquals(listOf("Good morning"), heard)
  }

  @Test fun leavingEndsItForGood() {
    val opening = opening()
    opening.readOnce("Good morning", household)
    opening.pageStopped(turning = true)
    opening.pageStopped(turning = false)
    assertEquals(0, playing)
    opening.recheck()
    opening.pageStopped(turning = true)
    opening.readOnce("Good morning", household)
    assertEquals(0, playing)
    assertEquals(listOf("Good morning"), heard)
  }

  @Test fun closingEndsItAlsoAfterATurn() {
    val opening = opening()
    opening.readOnce("Good morning", household)
    opening.pageStopped(turning = true)
    opening.end()
    assertEquals(0, playing)
  }

  @Test fun turnedBeforeTheReadingItIsReadOnceByTheNewPage() {
    val opening = opening()
    opening.pageStopped(turning = true)
    assertEquals(emptyList<String>(), heard)
    opening.readOnce("Good morning", household)
    opening.readOnce("Good morning", household)
    assertEquals(listOf("Good morning"), heard)
  }

  @Test fun guestModeDuringTheTurnEndsIt() {
    val opening = opening()
    opening.readOnce("Dentist at 9", household)
    opening.pageStopped(turning = true)
    allowed = household.copy(guests = true)
    opening.recheck()
    assertEquals(0, playing)
    allowed = household
    opening.recheck()
    opening.readOnce("Dentist at 9", household)
    assertEquals(listOf("Dentist at 9"), heard)
    assertEquals(0, playing)
  }

  @Test fun theLimitsCountFromTheFirstPage() {
    val opening = opening()
    assertEquals(60_000L, opening.leftMs(60_000L))
    clock += 40_000L
    opening.pageStopped(turning = true)
    assertEquals(20_000L, opening.leftMs(60_000L))
    assertEquals(560_000L, opening.leftMs(600_000L))
    clock += 700_000L
    assertEquals(0L, opening.leftMs(600_000L))
  }

  @Test fun privateItemsStayHiddenAfterATurnAndTheirReadingEnds() {
    allowed = maya
    val opening = opening()
    opening.readOnce("Maya, call the bank", maya)
    assertFalse(opening.holdOver.value)
    opening.endHold()
    opening.recheck()
    assertEquals(0, playing)
    opening.pageStopped(turning = true)
    assertTrue(opening.holdOver.value)
  }

  /** Android ended the page behind another app and builds it again from what was saved. */
  @Test fun aPageBuiltFromSavedStateIsTheSameOpening() {
    clock = 200_000L
    val again = opening(openedAtMs = 100_000L, spoken = true)
    assertTrue("a minute has long passed", again.holdOver.value)
    again.readOnce("Good morning", household)
    assertEquals(emptyList<String>(), heard)
    assertFalse("a clock that began anew can't hide or close it early", opening(openedAtMs = 900_000L).holdOver.value)
    assertEquals(600_000L, opening(openedAtMs = 900_000L).leftMs(600_000L))
  }
}
