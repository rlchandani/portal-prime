/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** microWakeWord's rule: the mean of the last three probabilities must clear 0.5 (retuned on Family for recall). */
class WakeScoreTest {
  private fun scoreOf(vararg q8: Int) = q8.fold(WakeScore()) { s, q -> s.next(q) }

  @Test fun nothingTriggersBeforeTheWindowIsFull() {
    val two = scoreOf(255, 255)
    assertEquals(0f, two.mean)
    assertFalse(two.triggered)
    assertTrue(two.next(255).triggered)
  }

  @Test fun theMeanMustClearTheCutoff() {
    // 0.5 × 256 = 128: three frames of 128 stay at it, 129 clears it.
    assertFalse(scoreOf(128, 128, 128).triggered)
    assertTrue(scoreOf(129, 129, 129).triggered)
  }

  @Test fun oneConfidentFrameAmongDoubtfulOnesIsNotAWake() {
    assertFalse(scoreOf(30, 255, 30).triggered)
  }

  @Test fun aNearMissUnderThePublishedCutoffNowWakes() {
    // Far below the published 0.97 over five, but a wake now.
    assertTrue(scoreOf(150, 160, 155).triggered)
  }

  @Test fun theLoudestOrdinarySpeechHeardOnFamilyStaysFarBelow() {
    // The loudest ordinary speech heard on Family: a 3-window mean of 0.05 (13 of 256).
    assertFalse(scoreOf(13, 13, 13).triggered)
    assertFalse(scoreOf(0, 255, 120).triggered)
  }

  @Test fun onlyTheNewestThreeCount() {
    val s = scoreOf(0, 0, 0, 255, 255, 255)
    assertEquals(listOf(255, 255, 255), s.recent)
    assertTrue(s.triggered)
  }

  @Test fun outOfRangeOutputsAreClamped() {
    assertEquals(listOf(0, 255), scoreOf(-5, 999).recent)
  }

  @Test fun scoringNeverMutatesThePreviousScore() {
    val before = scoreOf(1, 2)
    before.next(3)
    assertEquals(listOf(1, 2), before.recent)
  }
}
