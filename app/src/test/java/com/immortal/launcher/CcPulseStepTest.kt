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

class CcPulseStepTest {
  @Test fun pulsesRedrawOnEverySecondFrameAt60Hz() {
    val frames = (0 until 396).map { ccPulseStep(it * (1000f / 60f) / 6_600f) }
    assertTrue("${frames.distinct().size} redraws", frames.distinct().size in 190..200)
    assertEquals(0f, ccPulseStep(0f), 0f)
    assertTrue(frames.zipWithNext().all { (a, b) -> b >= a && b - a < 0.011f })
  }
}
