/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import org.junit.Assert.assertEquals
import org.junit.Test

/** How a personal Home card comes in: the same soft fade and rise as before, without an extra buffer per card. */
class WhosThereCardArrivalTest {
  private fun at(shown: Float): GraphicsLayerScope = GraphicsLayerScope().apply { cardArrival(shown) }

  @Test fun fadesWithoutAnExtraBuffer() {
    for (shown in listOf(0f, 0.5f, 1f)) assertEquals(CompositingStrategy.ModulateAlpha, at(shown).compositingStrategy)
  }

  @Test fun startsUnseenALittleLowerAndEndsInPlace() {
    assertEquals(0f, at(0f).alpha, 0f)
    assertEquals(18f, at(0f).translationY, 0f)
    assertEquals(0.5f, at(0.5f).alpha, 0f)
    assertEquals(9f, at(0.5f).translationY, 0f)
    assertEquals(1f, at(1f).alpha, 0f)
    assertEquals(0f, at(1f).translationY, 0f)
  }
}
