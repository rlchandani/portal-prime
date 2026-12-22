/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeEditSessionTest {
  private val idle = HomeEditSession.IDLE_MS
  private val step = HomeEditSession.STEP_MS

  @Test fun customizeClosesAfterFiveUntouchedMinutes() {
    HomeEditSession.touched(1_000)
    assertEquals(step, HomeEditSession.nextCheckMs(1_000, homeFocused = true))
    assertEquals(10L, HomeEditSession.nextCheckMs(1_000 + idle - 10, homeFocused = true))
    assertNull(HomeEditSession.nextCheckMs(1_000 + idle, homeFocused = true))
  }

  @Test fun aTouchStartsTheCountAgain() {
    HomeEditSession.touched(0)
    HomeEditSession.touched(idle - 1)
    assertEquals(step, HomeEditSession.nextCheckMs(idle, homeFocused = true))
    assertNull(HomeEditSession.nextCheckMs(2 * idle - 1, homeFocused = true))
  }

  @Test fun timeInThePickerOrASetupScreenIsNotIdle() {
    HomeEditSession.touched(0)
    assertEquals(step, HomeEditSession.nextCheckMs(idle + 5, homeFocused = false))
    assertEquals("counted from the last look at the picker", step, HomeEditSession.nextCheckMs(idle + 10, homeFocused = true))
    assertNull(HomeEditSession.nextCheckMs(2 * idle + 5, homeFocused = true))
  }

  @Test fun everyPhotoFrameIsAnnounced() {
    val before = HomeEditSession.framesShown.value
    HomeEditSession.frameShown()
    assertNotEquals(before, HomeEditSession.framesShown.value)
  }
}
