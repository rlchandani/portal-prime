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

/** Home UX #2 (mock h2-after): Today's facts and to-do row scale with the slot. */
class HomeTodayLayoutTest {
  @Test fun theStandardSlotUsesTheApprovedSizes() {
    val m = HomeTodayLayout.metrics(1f)
    assertEquals(20f, m.labelSp, 0.01f)
    assertEquals(34f, m.valueSp, 0.01f)
    assertEquals(58f, m.todoHeightDp, 0.01f)
    assertEquals(16f, m.todoRadiusDp, 0.01f)
  }

  @Test fun everySizeScalesTogether() {
    val base = HomeTodayLayout.metrics(1f)
    val big = HomeTodayLayout.metrics(1.5f)
    assertEquals(base.labelSp * 1.5f, big.labelSp, 0.01f)
    assertEquals(base.valueSp * 1.5f, big.valueSp, 0.01f)
    assertEquals(base.rowGapDp * 1.5f, big.rowGapDp, 0.01f)
    assertEquals(base.todoHeightDp * 1.5f, big.todoHeightDp, 0.01f)
    assertEquals(base.todoTextSp * 1.5f, big.todoTextSp, 0.01f)
  }

  @Test fun shortValuesKeepTheFullSize() {
    // A 1x1 card's facts column is ~188 dp wide.
    assertEquals(34f, HomeTodayLayout.valueSp("46°", 1f, 188f), 0.01f)
    assertEquals(34f, HomeTodayLayout.valueSp("7:41 AM", 1f, 188f), 0.01f)
    // "Waning crescent" wraps between its words; "crescent" fits at full size.
    assertEquals(34f, HomeTodayLayout.valueSp("Waning crescent", 1f, 188f), 0.01f)
  }

  @Test fun aLongWordShrinksToFitItsColumnWithinAFloor() {
    val narrow = HomeTodayLayout.valueSp("Waxing gibbous", 1f, 120f)
    assertTrue(narrow < 34f)
    assertEquals(120f / (7 * 0.58f), narrow, 0.01f)
    assertEquals(34f * 0.7f, HomeTodayLayout.valueSp("Unavailable", 1f, 60f), 0.01f)
  }

  @Test fun anUnmeasuredColumnOrEmptyValueKeepsTheScaledSize() {
    assertEquals(34f * 1.2f, HomeTodayLayout.valueSp("Waning crescent", 1.2f, Float.POSITIVE_INFINITY), 0.01f)
    assertEquals(34f, HomeTodayLayout.valueSp("", 1f, 100f), 0.01f)
  }
}
