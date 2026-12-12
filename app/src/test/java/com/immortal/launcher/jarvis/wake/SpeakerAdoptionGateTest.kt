/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Implicit enrollment adopts a wake only after Jarvis opened for it and stayed open ([SpeakerAdoptionGate]). */
class SpeakerAdoptionGateTest {
  private val confirm = SpeakerAdoptionGate.CONFIRM_MS
  private fun candidate(at: Long) = SpeakerAdoptionGate.Candidate(SpeakerMatch("who:1", 9.0, null, 2.787), FloatArray(4), at)

  @Test fun adoptsOnceJarvisStayedOpenLongEnough() {
    val c = candidate(1_000)
    val g = SpeakerAdoptionGate().heard(c).opened(1_400)
    assertNull(g.due(1_400 + confirm - 1))
    assertTrue(g.due(1_400 + confirm) === c)
    assertNull(g.adopted().due(1_400 + confirm))
  }

  @Test fun theCardClosingEarlyIsACancel() {
    val g = SpeakerAdoptionGate().heard(candidate(1_000)).opened(1_400).hostResumed(1_400 + confirm - 1)
    assertNull(g.due(1_400 + confirm))
  }

  @Test fun theCardClosingLateKeepsTheAdoption() {
    val g = SpeakerAdoptionGate().heard(candidate(1_000)).opened(1_400).hostResumed(1_400 + confirm)
    assertTrue(g.due(1_400 + confirm) != null)
  }

  @Test fun neverAdoptsWithoutJarvisOpening() {
    assertNull(SpeakerAdoptionGate().heard(candidate(1_000)).due(1_000_000))
    assertNull(SpeakerAdoptionGate().heard(candidate(1_000)).dropped().opened(1_200).due(1_000_000))
    assertNull(SpeakerAdoptionGate().opened(1_000).due(1_000_000))
  }

  @Test fun aStaleCandidateBelongsToNoSession() {
    val g = SpeakerAdoptionGate().heard(candidate(1_000)).opened(1_000 + SpeakerAdoptionGate.OPEN_WINDOW_MS + 1)
    assertNull(g.pending)
    assertNull(g.due(1_000_000))
  }

  @Test fun aHostResumeBeforeOpeningDoesNotClearTheCandidate() {
    // Lifecycle noise while arbitrating must not drop a wake that has not opened Jarvis yet.
    val g = SpeakerAdoptionGate().heard(candidate(1_000)).hostResumed(1_100).opened(1_200)
    assertTrue(g.due(1_200 + confirm) != null)
  }
}
