/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** Home UX #2 (owner "aligned" 2026-12-04): widgets scale their content with the slot. */
class HomeWidgetScaleTest {
  @Test fun theStandardPortalPlusSlotIsTheBaseSize() {
    assertEquals(1f, HomeWidgetScale.of(456f, 400f), 0.001f)
  }

  @Test fun theTighterAxisWins() {
    // A two-wide card is no taller, so its type stays at the base size.
    assertEquals(1f, HomeWidgetScale.of(936f, 400f), 0.001f)
    assertEquals(0.75f, HomeWidgetScale.of(342f, 400f), 0.001f)
    assertEquals(1.2f, HomeWidgetScale.of(912f, 480f), 0.001f)
  }

  @Test fun scaleIsClampedForTinyAndHugeSlots() {
    assertEquals(HomeWidgetScale.MIN, HomeWidgetScale.of(120f, 100f), 0.001f)
    assertEquals(HomeWidgetScale.MAX, HomeWidgetScale.of(4000f, 4000f), 0.001f)
  }

  @Test fun unmeasuredAxesAreIgnored() {
    assertEquals(1f, HomeWidgetScale.of(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY), 0.001f)
    assertEquals(0.8f, HomeWidgetScale.of(Float.POSITIVE_INFINITY, 320f), 0.001f)
    assertEquals(1f, HomeWidgetScale.of(0f, Float.NaN), 0.001f)
    assertEquals(1.5f, HomeWidgetScale.of(684f, -1f), 0.001f)
  }
}
