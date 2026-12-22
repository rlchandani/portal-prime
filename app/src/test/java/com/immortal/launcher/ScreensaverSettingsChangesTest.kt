/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which screensaver changes rebuild a frame that is already showing. */
class ScreensaverSettingsChangesTest {
  private val base = ScreensaverConfig.Settings()

  @Test fun theSameSettingsPushedAgainNeverRebuild() {
    assertFalse(ScreensaverSettingsChanges.needsRebuild(base, base.copy()))
  }

  @Test fun whatTheFrameShowsRebuildsIt() {
    assertTrue(ScreensaverSettingsChanges.needsRebuild(base, base.copy(intervalSec = base.intervalSec + 10)))
    assertTrue(ScreensaverSettingsChanges.needsRebuild(base, base.copy(shuffle = !base.shuffle)))
    assertTrue(ScreensaverSettingsChanges.needsRebuild(base, base.copy(folderPath = "/storage/emulated/0/DCIM/Family")))
  }

  @Test fun liveSettingsDoNot() {
    assertFalse(ScreensaverSettingsChanges.needsRebuild(base, base.copy(photoPlace = !base.photoPlace)))
    assertFalse(ScreensaverSettingsChanges.needsRebuild(base, base.copy(calendarEnabled = !base.calendarEnabled)))
    assertFalse(ScreensaverSettingsChanges.needsRebuild(base, base.copy(nightClockBrightness = base.nightClockBrightness + 5)))
    assertFalse(ScreensaverSettingsChanges.needsRebuild(base, base.copy(batterySaver = !base.batterySaver)))
  }
}
