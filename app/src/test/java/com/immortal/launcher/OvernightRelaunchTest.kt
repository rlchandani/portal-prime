/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** A frame that is already up follows the overnight window when it's relaunched. */
class OvernightRelaunchTest {
  @Test fun aDayFrameBecomesTheNightClockWhenTheWindowStarts() {
    assertEquals(OvernightRelaunch.RECREATE, OvernightRelaunch.of(OvernightFrame.DAY, OvernightFrame.NIGHT_CLOCK))
    assertEquals(OvernightRelaunch.RECREATE, OvernightRelaunch.of(OvernightFrame.DAY, OvernightFrame.NIGHT_PHOTO))
  }

  @Test fun aDarkOvernightSleepsTheScreen() {
    assertEquals(OvernightRelaunch.SLEEP, OvernightRelaunch.of(OvernightFrame.DAY, OvernightFrame.SLEEP))
  }

  @Test fun theNightClockReturnsToPhotosInTheMorning() {
    assertEquals(OvernightRelaunch.RECREATE, OvernightRelaunch.of(OvernightFrame.NIGHT_CLOCK, OvernightFrame.DAY))
  }

  @Test fun sameModeKeepsTheLiveFrame() {
    assertEquals(OvernightRelaunch.KEEP, OvernightRelaunch.of(OvernightFrame.DAY, OvernightFrame.DAY))
    assertEquals(OvernightRelaunch.KEEP, OvernightRelaunch.of(OvernightFrame.NIGHT_CLOCK, OvernightFrame.NIGHT_CLOCK))
  }
}
