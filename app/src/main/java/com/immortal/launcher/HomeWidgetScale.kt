/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * How much a Home widget's content grows or shrinks with its slot (owner rule: widgets scale type,
 * controls and spacing with the slot, never just padding or stretch). The approved sizes are drawn
 * for the standard 1x1 Portal+ card; other slots scale them by the tighter of the two axes. Pure.
 */
internal object HomeWidgetScale {
  /** The standard Portal+ 1x1 card the approved sizes are drawn for. */
  const val BASE_WIDTH_DP = 456f
  const val BASE_HEIGHT_DP = 400f
  const val MIN = 0.7f
  const val MAX = 1.6f

  /**
   * The scale for a card measuring [widthDp] x [heightDp]. An unmeasured axis (zero, negative,
   * unbounded or NaN) is ignored; with neither axis measured the base size is used.
   */
  fun of(widthDp: Float, heightDp: Float): Float {
    val ratios = listOfNotNull(ratio(widthDp, BASE_WIDTH_DP), ratio(heightDp, BASE_HEIGHT_DP))
    return (ratios.minOrNull() ?: 1f).coerceIn(MIN, MAX)
  }

  private fun ratio(measured: Float, base: Float): Float? =
      if (measured.isFinite() && measured > 0f) measured / base else null
}
