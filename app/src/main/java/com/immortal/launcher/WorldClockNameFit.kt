/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** How a clock's name is drawn: its type multiplied by [scale], on [lines] lines. */
internal data class WorldClockNameFit(val scale: Float, val lines: Int)

/** Below this a name wraps instead, where the layout has a second line. */
private const val ONE_LINE_MIN = .7f
/** Glyph widths don't shrink exactly in step with the type size. */
private const val ROUNDING = .98f
private val TWO_LINE_SCALES = listOf(1f, .9f, .8f, .7f, .6f)

/**
 * Fits a name measuring [width] (one line, at the design size) into [available], without ever cutting it: as it is,
 * a little smaller, on two lines where [twoLinesFit] says they hold it at a scale, else as small as one line needs.
 */
internal fun worldClockNameFit(available: Float, width: Float, twoLinesFit: ((Float) -> Boolean)? = null): WorldClockNameFit {
  if (!available.isFinite() || available <= 0f || !width.isFinite() || width <= available) return WorldClockNameFit(1f, 1)
  val oneLine = available / width * ROUNDING
  if (oneLine < ONE_LINE_MIN && twoLinesFit != null) {
    TWO_LINE_SCALES.firstOrNull { it > oneLine && twoLinesFit(it) }?.let { return WorldClockNameFit(it, 2) }
  }
  return WorldClockNameFit(oneLine, 1)
}

/** The row widget's "City · Weekday" keeps the weekday until the name would have to shrink noticeably for it. */
internal fun worldClockCaptionShowsDay(available: Float, withDay: Float): Boolean =
    worldClockNameFit(available, withDay).scale >= CAPTION_DAY_MIN

private const val CAPTION_DAY_MIN = .8f
