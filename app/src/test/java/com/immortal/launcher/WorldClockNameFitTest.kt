/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Names on both world clock widgets shrink or wrap; they are never cut. */
class WorldClockNameFitTest {
  @Test fun aNameThatFitsIsLeftAlone() =
      assertEquals(WorldClockNameFit(1f, 1), worldClockNameFit(300f, 200f))

  @Test fun aSlightlyLongNameShrinksToOneLine() {
    val fit = worldClockNameFit(300f, 330f)
    assertEquals(1, fit.lines)
    assertTrue(330f * fit.scale <= 300f)
    assertTrue(fit.scale > .85f)
  }

  @Test fun aLongNameWrapsWhereThereIsRoomForTwoLines() {
    val fit = worldClockNameFit(300f, 520f) { scale -> scale <= .9f }
    assertEquals(2, fit.lines)
    assertTrue(fit.scale <= .9f && fit.scale > .7f)
  }

  @Test fun withoutASecondLineItKeepsShrinkingRatherThanCutting() {
    listOf(500f, 900f, 4000f).forEach { width ->
      val fit = worldClockNameFit(300f, width) { false }
      assertEquals(1, fit.lines)
      assertTrue("$width", width * fit.scale <= 300f)
    }
  }

  @Test fun unmeasuredWidthsKeepTheDesignSize() {
    listOf(Float.NaN, 0f, -1f, Float.POSITIVE_INFINITY).forEach { assertEquals(WorldClockNameFit(1f, 1), worldClockNameFit(it, 200f)) }
  }

  // The row widget's caption: "New York · Tuesday".
  @Test fun theRowDropsTheDayBeforeTheNameGetsSmall() {
    assertTrue(worldClockCaptionShowsDay(available = 300f, withDay = 290f))
    assertTrue(worldClockCaptionShowsDay(available = 300f, withDay = 340f))
    assertFalse(worldClockCaptionShowsDay(available = 300f, withDay = 420f))
  }
}
