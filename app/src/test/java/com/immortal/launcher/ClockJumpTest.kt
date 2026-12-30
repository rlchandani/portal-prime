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

/** A Portal announces itself again only when the others would have dropped what it sent before. */
class ClockJumpTest {
  private var offset = 1_000_000L
  private val limit = HouseholdMessage.MAX_SKEW_MS

  @Test fun aClockSetAfterAPowerCutCountsOnce() {
    val jump = ClockJump { offset }
    assertFalse("nothing changed", jump.jumped())
    offset += 40 * 365 * 24 * 60 * 60_000L
    assertTrue(jump.jumped())
    assertFalse("Android repeats the event", jump.jumped())
    offset -= limit + 1
    assertTrue("set back", jump.jumped())
  }

  @Test fun theUsualSmallCorrectionsStaySilentUntilTheyAddUp() {
    val jump = ClockJump { offset }
    offset += limit
    assertFalse(jump.jumped())
    offset += 1
    assertTrue(jump.jumped())
  }

  /** What makes it necessary: the same message, seen by a Portal whose clock is right. */
  @Test fun aMessageFromBeforeTheJumpIsDropped() {
    val key = ByteArray(HouseholdKey.SIZE)
    fun heard(skew: Long) = HouseholdMessage.authenticate(HouseholdMessage.encode(
        HouseholdMessage("chores_rev", "den", 10_000_000L - skew, "n1", org.json.JSONObject()), key), key, 10_000_000L) != null
    assertEquals(listOf(true, false), listOf(heard(limit), heard(limit + 1)))
  }
}
