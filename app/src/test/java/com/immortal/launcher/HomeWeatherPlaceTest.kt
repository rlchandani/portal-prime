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

/** The city's name on Home's Weather card is seen whole or not at all. */
class HomeWeatherPlaceTest {
  @Test fun aNameTheCardWouldCutIsLeftOut() {
    assertTrue("fits exactly", weatherPlaceShown(bottomPx = 152, viewportPx = 152, scrolledPx = 0))
    assertFalse("cut by one pixel", weatherPlaceShown(bottomPx = 152, viewportPx = 151, scrolledPx = 0))
  }

  @Test fun scrollingShowsIt() = assertTrue(weatherPlaceShown(bottomPx = 152, viewportPx = 135, scrolledPx = 1))

  @Test fun withoutAScrollingPartItIsShown() = assertTrue(weatherPlaceShown(bottomPx = 152, viewportPx = 0, scrolledPx = 0))
}
