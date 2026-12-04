/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The Today card's sizes at a [HomeWidgetScale] (Home UX #2, mock h2-after): a 2 x 2 grid of facts
 * (20 sp label over a 34 sp value at the standard slot) and the to-do as a 58 dp full-width row.
 * Pure, so the fitting rules are JVM-tested (HomeTodayLayoutTest).
 */
internal object HomeTodayLayout {
  data class Metrics(
      val labelSp: Float,
      val valueSp: Float,
      val rowGapDp: Float,
      val columnGapDp: Float,
      val lineGapDp: Float,
      val todoHeightDp: Float,
      val todoRadiusDp: Float,
      val todoTextSp: Float,
      val todoTrailingSp: Float,
      val rowTextSp: Float,
  )

  const val LABEL_SP = 20f
  const val VALUE_SP = 34f
  const val TODO_HEIGHT_DP = 58f
  /** Line height as a share of the font size. */
  const val LINE = 1.25f
  /** A semibold glyph's average advance as a share of the font size (Inter-like UI type). */
  private const val GLYPH_SHARE = 0.58f
  /** A value never shrinks below this share of its scaled size to fit a word. */
  private const val MIN_VALUE_SHARE = 0.7f

  fun metrics(scale: Float): Metrics = Metrics(
      labelSp = LABEL_SP * scale,
      valueSp = VALUE_SP * scale,
      rowGapDp = 18f * scale,
      columnGapDp = 20f * scale,
      lineGapDp = 14f * scale,
      todoHeightDp = TODO_HEIGHT_DP * scale,
      todoRadiusDp = 16f * scale,
      todoTextSp = 24f * scale,
      todoTrailingSp = 20f * scale,
      rowTextSp = 24f * scale,
  )

  /**
   * The value's size in a column [columnWidthDp] wide: the scaled 34 sp, made smaller only when
   * its longest word would not fit on one line ("Waning crescent" wraps between its words instead
   * of breaking one), and never below 70% of the scaled size.
   */
  fun valueSp(value: String, scale: Float, columnWidthDp: Float): Float {
    val full = VALUE_SP * scale
    val longest = value.split(' ').maxOfOrNull { it.length } ?: 0
    if (longest == 0 || !columnWidthDp.isFinite() || columnWidthDp <= 0f) return full
    val fits = columnWidthDp / (longest * GLYPH_SHARE)
    return minOf(full, fits).coerceAtLeast(full * MIN_VALUE_SHARE)
  }
}
