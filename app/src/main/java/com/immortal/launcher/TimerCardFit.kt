/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What fits on the Timers card, from sizes in pixels. Pure (TimerCardFitTest). */
internal object TimerCardFit {
  /** The indices of [widths] on each line, filled from the start like a FlowRow. */
  fun lines(widths: List<Int>, gap: Int, maxWidth: Int): List<List<Int>> {
    val lines = mutableListOf<MutableList<Int>>()
    var used = 0
    widths.forEachIndexed { index, width ->
      if (lines.isEmpty() || used + gap + width > maxWidth) {
        lines += mutableListOf(index)
        used = width
      } else {
        lines.last() += index
        used += gap + width
      }
    }
    return lines
  }

  fun linesHeight(count: Int, lineHeight: Int, gap: Int): Int = if (count == 0) 0 else count * lineHeight + (count - 1) * gap

  /** How many of [often] fit in front of [fixed] (the minutes and Custom), which always keep their place in [room]. */
  fun favourites(often: List<Int>, fixed: List<Int>, gap: Int, maxWidth: Int, lineHeight: Int, room: Int): Int =
      (often.size downTo 1).firstOrNull { count ->
        linesHeight(lines(often.take(count) + fixed, gap, maxWidth).size, lineHeight, gap) <= room
      } ?: 0

  /** The standard card is 396 dp wide inside; the turned small Portal's column 262. */
  private const val PAUSED_TIME_MIN_DP = 380f

  /** Whether a paused timer's line has room for its time left beside "Paused" and the name. */
  fun showsPausedTime(widthDp: Float, fontScale: Float): Boolean = widthDp >= PAUSED_TIME_MIN_DP * fontScale

  /**
   * How many of [count] other timers get a whole line ([line] high) in [room]. When not all do, the line that says
   * how many are left ([more] high) keeps its place too.
   */
  fun others(count: Int, line: Int, more: Int, room: Int): Int =
      if (count * line <= room) count else ((room - more) / line).coerceIn(0, count)
}
