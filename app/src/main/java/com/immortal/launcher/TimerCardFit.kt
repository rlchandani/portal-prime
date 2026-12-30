/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What fits on the Timers card, from measured sizes in pixels. Pure (TimerCardFitTest). */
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

  /**
   * How many of the other timers ([heights], in order) get a whole line in [room]. When not all do, the line that
   * says how many are left ([more] high) keeps its place too.
   */
  fun others(heights: List<Int>, more: Int, room: Int): Int {
    if (heights.sum() <= room) return heights.size
    var left = room - more
    return heights.takeWhile { height -> left -= height; left >= 0 }.size
  }
}
