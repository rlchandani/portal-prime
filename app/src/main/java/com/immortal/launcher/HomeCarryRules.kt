/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.HomeWidgetStore.Slot
import kotlin.math.roundToInt

/**
 * Carrying a widget to another Home page (owner-approved mock h5, 2026-12-04): hold it at the screen
 * edge and the page turns; drop it on the page that slid in. Pure and unit-tested (HomeCarryRulesTest).
 */
internal object HomeCarryRules {
  const val DWELL_MS = 500L
  const val EDGE_BAND_DP = 56f

  /** Fires -1 / +1 once when the pointer has stayed in the left / right edge band for [DWELL_MS]. */
  class EdgeDwell {
    private var side = 0
    private var since = 0L
    private var fired = false

    fun feed(x: Float, width: Float, band: Float, nowMs: Long, canLeft: Boolean, canRight: Boolean): Int {
      val here = when {
        x <= band && canLeft -> -1
        x >= width - band && canRight -> 1
        else -> 0
      }
      if (here != side) { side = here; since = nowMs; fired = false; return 0 }
      if (here == 0 || fired || nowMs - since < DWELL_MS) return 0
      fired = true
      return here
    }

    fun reset() { side = 0; since = 0L; fired = false }
  }

  /**
   * Where a carried card dropped on [page] lands: the slot under its top-left when that's one of
   * [spots] (where it fits), else the nearest spot on that page that fits, else null (no room).
   * [halfRows] is the card's height in half-rows (2 = one slot row); slot rows are 0..1.
   */
  fun dropSlot(
      cardLeft: Float, cardTop: Float, columnStep: Float, rowStep: Float,
      columns: Int, halfRows: Int, page: Int, spots: List<Slot>,
  ): Slot? {
    val column = (cardLeft / columnStep).roundToInt().coerceIn(0, (4 - columns).coerceAtLeast(0))
    val row = (cardTop / rowStep / 2f).roundToInt().coerceIn(0, ((4 - halfRows) / 2).coerceAtLeast(0))
    val onPage = spots.filter { it.page == page }
    onPage.firstOrNull { it.column == column && it.row == row }?.let { return it }
    return onPage.minByOrNull { (it.column - column) * (it.column - column) + 4 * (it.row - row) * (it.row - row) }
  }
}
