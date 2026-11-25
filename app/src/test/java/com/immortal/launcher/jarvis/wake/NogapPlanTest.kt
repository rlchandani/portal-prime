/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure byte math and caps of the zero-gap handoff format. */
class NogapPlanTest {
  @Test fun bytesForMsIs16kHzMono16BitAndSampleAligned() {
    assertEquals(0, NogapPlan.bytesForMs(0))
    // 300 ms * 16000 * 2 bytes / 1000 = 9600 bytes
    assertEquals(9_600, NogapPlan.bytesForMs(300))
    // 4000 ms -> 128000 bytes
    assertEquals(128_000, NogapPlan.bytesForMs(4_000))
  }

  @Test fun bytesForMsNeverLeavesAStraySplitSample() {
    // 1 ms -> 16 samples -> 32 bytes; any count is always even (a whole 16-bit sample).
    for (ms in 0L..50L) assertEquals(0, NogapPlan.bytesForMs(ms) and 1)
  }

  @Test fun negativeDurationsClampToZero() {
    assertEquals(0, NogapPlan.bytesForMs(-100))
  }

  @Test fun prerollFitsInsideTheCap() {
    assertEquals(NogapPlan.bytesForMs(NogapPlan.PREROLL_MS), NogapPlan.prerollCapacityBytes())
    assertEquals(NogapPlan.bytesForMs(NogapPlan.CAP_MS), NogapPlan.capBytes())
    assertTrue("pre-roll must be smaller than the whole-buffer cap",
        NogapPlan.prerollCapacityBytes() < NogapPlan.capBytes())
  }
}
