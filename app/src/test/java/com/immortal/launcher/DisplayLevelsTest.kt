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
}
