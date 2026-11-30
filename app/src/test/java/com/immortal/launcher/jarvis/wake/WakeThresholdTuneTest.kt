/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The pure validator that gates the live openWakeWord detection threshold: only (0,1) finite values are
 * accepted, so a boundary/NaN override can never silently mis-tune "Hey Jarvis". */
class WakeThresholdTuneTest {
  @Test fun acceptsValuesStrictlyInsideTheOpenInterval() {
    assertEquals(0.45f, WakeThresholdTune.validThreshold(0.45f))
    assertEquals(0.01f, WakeThresholdTune.validThreshold(0.01f))
    assertEquals(0.99f, WakeThresholdTune.validThreshold(0.99f))
  }

  @Test fun rejectsTheBoundariesZeroAndOne() {
    assertNull(WakeThresholdTune.validThreshold(0f))
    assertNull(WakeThresholdTune.validThreshold(1f))
  }

  @Test fun rejectsOutOfRangeAndNonFinite() {
    assertNull(WakeThresholdTune.validThreshold(-0.5f))   // the "unset" sentinel (-1) lands here
    assertNull(WakeThresholdTune.validThreshold(1.5f))
    assertNull(WakeThresholdTune.validThreshold(Float.NaN))
    assertNull(WakeThresholdTune.validThreshold(Float.POSITIVE_INFINITY))
  }
}
