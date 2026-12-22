/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayLevelsTest {
  @Test fun everyChosenBrightnessReadsBackAsItself() {
    for (percent in 1..100) assertEquals(percent, DisplayControl.brightnessPercentOf(DisplayControl.brightnessRaw(percent)))
  }

  @Test fun brightnessStaysInTheSystemRange() {
    assertEquals(3, DisplayControl.brightnessRaw(0))
    assertEquals(255, DisplayControl.brightnessRaw(100))
    assertEquals(100, DisplayControl.brightnessPercentOf(255))
    assertEquals(0, DisplayControl.brightnessPercentOf(0))
  }

  @Test fun theVolumeSliderStaysWhereItWasPutButFollowsARealChange() {
    for (percent in 0..100) assertEquals(percent, DisplayControl.volumeShown(percent, DisplayControl.volumeStep(percent, 15), 15))
    assertEquals("a volume key turned it down", 46, DisplayControl.volumeShown(50, 7, 15))
    assertEquals("muted", 0, DisplayControl.volumeShown(50, 0, 15))
    assertEquals("no audio service", 50, DisplayControl.volumeShown(50, 0, 0))
  }
}
