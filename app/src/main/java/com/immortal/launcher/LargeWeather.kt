/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What "Larger weather" writes on the photo screen, and how large. Pure. */
internal object LargeWeather {
  /** The temperature now, as the small weather writes it. */
  fun now(today: Weather.Today): String = "${Weather.emoji(today.code)} ${today.temp}°"

  /** Today's high and low, written as on Home; null when unknown, or when that day is over. */
  fun range(today: Weather.Today?, nowMillis: Long): String? {
    val hi = today?.hi ?: return null
    val lo = today.lo ?: return null
    if (today.endsAt == null || nowMillis >= today.endsAt) return null
    return "H: ${maxOf(hi, today.temp)}° · L: ${minOf(lo, today.temp)}°"
  }

  /**
   * Text size in sp for a screen [shortSideDp] across and a face at [sizeScale] percent. A small face keeps its
   * proportions; a very large one, whose small weather has grown with it, gets a step more rather than several times it.
   */
  fun textSp(shortSideDp: Float, sizeScale: Int = 100): Float {
    val face = sizeScale / 100f
    val screen = BASE_SP * (shortSideDp / BASE_SCREEN_DP).coerceIn(1f, MAX_GROWTH)
    return maxOf(screen * minOf(1f, face), SMALL_SP * face * LEAST_STEP)
  }

  /**
   * The widest the line may be, in px, so it meets neither its neighbour across the bottom of the screen (the caption,
   * and the now-playing card where that sits there: [NOW_PLAYING_DP]) nor the clock column's own cap.
   */
  fun availablePx(cls: LayoutClass, widthPx: Int, density: Float): Float {
    val width = widthPx / density
    val grid = ScreensaverLayout.grid(cls)
    val side = (grid?.sideDp ?: LARGE_SIDE_DP).toFloat()
    val free = width - side - besideDp(cls, width)
    val cap = grid?.let { it.clockMaxFraction * width } ?: (width - side * 2)
    // A screen too narrow for both (a 960 dp television) keeps a readable line rather than none.
    return minOf(cap, maxOf(free, width * LEAST_SHARE)) * density
  }

  /** What the other bottom corner takes of a screen [widthDp] wide: its margin, its widest content and a gap. */
  fun besideDp(cls: LayoutClass, widthDp: Float): Float {
    val grid = ScreensaverLayout.grid(cls)
    val neighbour = if (grid?.topStack == true) grid.captionMaxFraction * widthDp else NOW_PLAYING_DP
    return (grid?.sideDp ?: LARGE_SIDE_DP) + neighbour + NEIGHBOUR_GAP_DP
  }

  /** How much of its size the line keeps to fit [availablePx]: 1 unless the texts are unusually long. */
  fun fit(nowPx: Float, rangePx: Float, gapPx: Float, availablePx: Float): Float {
    val texts = nowPx + rangePx
    return if (texts <= 0f) 1f else ((availablePx - gapPx - ROUNDING_PX) / texts).coerceIn(0f, 1f)
  }

  /** The high and low beside it. */
  const val RANGE_SHARE = .5f
  private const val BASE_SP = 36f
  /** The small weather's size at 100 percent (FaceRenderer). */
  private const val SMALL_SP = 22f
  private const val LEAST_STEP = 1.3f
  const val GAP_DP = 16
  /** Each text is laid out in whole pixels, rounded up: without this the low could be cut off by one. */
  const val ROUNDING_PX = 2f
  /** The widest now-playing card: its padding, art, gap and text (AmbientMusicCardView). */
  const val NOW_PLAYING_DP = 702f
  private const val LARGE_SIDE_DP = 40
  private const val NEIGHBOUR_GAP_DP = 16f
  private const val LEAST_SHARE = .3f
  private const val BASE_SCREEN_DP = 800f
  private const val MAX_GROWTH = 1.7f
}
