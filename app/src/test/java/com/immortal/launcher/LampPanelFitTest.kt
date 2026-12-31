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

/** What the lamp's panel has: the screen without the header (112 dp or its buttons with 22 dp around, and a line) and 64 dp of edge. */
class LampPanelFitTest {
  private fun room(screenDp: Int, font: Float): Float = screenDp - maxOf(112f, 32f * font + 32f + 44f) - 1f - 64f

  @Test fun sidewaysOnTheSmallPortalAllOfItIsInSight() {
    listOf(1f, 1.15f, 1.3f).forEach { font ->
      val room = room(740, font)
      val fit = LampPanelFit.of(room, font)
      assertEquals("at $font", LampPanelFit.TIGHT, fit)
      assertTrue("at $font: ${fit.heightDp(font)} in $room", fit.heightDp(font) <= room)
    }
  }

  @Test fun theRoomyPanelHidTheRowThere() {
    assertEquals(700f, LampPanelFit.ROOMY.heightDp(1f), 0.1f)
    assertTrue(LampPanelFit.ROOMY.heightDp(1f) > room(740, 1f))
  }

  @Test fun whereItFitsThePanelStaysRoomy() {
    listOf(1f, 1.3f).forEach { font ->
      assertEquals("large Portal", LampPanelFit.ROOMY, LampPanelFit.of(room(1200, font), font))
      assertEquals("small Portal upright", LampPanelFit.ROOMY, LampPanelFit.of(room(1220, font), font))
    }
  }
}
