/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** The room of the "date • battery • weather" line under the photo screen's clock. Pure. */
internal object ClockMetaRow {
  /**
   * The date alone under a large centred clock (Bold) on a large screen wraps below it, at the clock's width. Every
   * other line has the width of its own texts, which is often more than a narrow time like 11:51 has.
   */
  fun wrapsUnderClock(cls: LayoutClass, clock: ClockSpec, texts: Int): Boolean =
      !cls.compact && texts == 1 && ScreensaverFaceLayout.centreKind(clock) != null

  /**
   * The widest the line may be, in px: in the middle the screen between its margins, else up to its neighbours. At the
   * bottom centre it grows to both sides, so it leaves the corner's room on both. The clock's own width ([clockPx]) is
   * always free.
   */
  fun availablePx(cls: LayoutClass, position: GridPosition, widthPx: Int, density: Float, clockPx: Int): Float {
    val room = when (position) {
      GridPosition.MIDDLE_CENTER -> widthPx - 2f * (ScreensaverLayout.grid(cls)?.sideDp ?: LARGE_SIDE_DP) * density
      GridPosition.BOTTOM_CENTER -> widthPx - 2f * LargeWeather.besideDp(cls, widthPx / density) * density
      else -> LargeWeather.availablePx(cls, widthPx, density)
    }
    return maxOf(room, clockPx.toFloat())
  }

  /** How much of its size the line keeps to fit [availablePx] whole: 1 while there is room for it. */
  fun share(textsPx: List<Float>, availablePx: Float): Float {
    val wanted = textsPx.sum()
    // Each text is laid out in whole pixels, rounded up.
    return if (wanted <= 0f) 1f else ((availablePx - textsPx.size) / wanted).coerceIn(0f, 1f)
  }

  private const val LARGE_SIDE_DP = 40
}
