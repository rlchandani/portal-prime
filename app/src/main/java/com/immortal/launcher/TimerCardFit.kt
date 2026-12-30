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

  /** Heights on the running card. [other] and [more] include the gap above them; the tight ones have none. */
  class RunningSizes(
      val time: Int, val tightTime: Int, val nameGap: Int, val name: Int, val tightName: Int,
      /** Above the buttons. */
      val above: Int, val chip: Int, val gap: Int, val other: Int, val more: Int,
  )

  /**
   * The running card: how many [others] get a line and how many [buttonRows] are drawn. The rest are counted on a line of
   * their own, or behind the name ([countWithName]). [tight]: smaller time and name; [stopBeside]: Stop on the time's line.
   */
  data class Running(
      val others: Int, val buttonRows: Int, val countWithName: Boolean = false, val tight: Boolean = false,
      val stopBeside: Boolean = false, val name: Boolean = true,
  )

  /**
   * What the running card shows whole in [room]. The time comes first, then the name, how many [others] there are, the
   * buttons ([buttonRows] when all are drawn) and the others' lines. While it rings, Stop is always there.
   */
  fun running(sizes: RunningSizes, buttonRows: Int, ringing: Boolean, others: Int, room: Int): Running {
    for (rows in buttonRows downTo (if (ringing) 1 else 0)) {
      val buttons = if (rows == 0) 0 else sizes.above + linesHeight(rows, sizes.chip, sizes.gap)
      val left = room - sizes.time - sizes.nameGap - sizes.name - buttons
      if (left >= 0) return withOthers(Running(0, rows), sizes, others, left)
    }
    val tight = Running(0, 0, tight = true, stopBeside = ringing)
    val left = room - sizes.tightName - (if (ringing) maxOf(sizes.tightTime, sizes.chip) else sizes.tightTime)
    return if (left >= 0) withOthers(tight, sizes, others, left) else tight.copy(countWithName = true, name = false)
  }

  private fun withOthers(plan: Running, sizes: RunningSizes, others: Int, left: Int): Running {
    val shown = others(others, sizes.other, sizes.more, left)
    val counted = shown == others || shown * sizes.other + sizes.more <= left
    return if (counted) plan.copy(others = shown) else plan.copy(countWithName = true)
  }

  /** The words above the starts: "Ready" and the hint below it. */
  enum class StartsHead(val ready: Boolean, val hint: Boolean) {
    READY_AND_HINT(true, true), READY(true, false), HINT(false, true), NONE(false, false)
  }

  /** Heights on the card without a timer; [hintGap] is between "Ready" and the hint, [above] over the buttons. */
  class StartsSizes(val ready: Int, val hint: Int, val hintGap: Int, val above: Int, val chip: Int, val gap: Int) {
    fun top(head: StartsHead): Int = when (head) {
      StartsHead.READY_AND_HINT -> ready + hintGap + hint + above
      StartsHead.READY -> ready + above
      StartsHead.HINT -> hint + above
      StartsHead.NONE -> 0
    }
  }

  /** The first [favourites] and [minutes] are drawn, then Custom. */
  data class Starts(val head: StartsHead, val favourites: Int, val minutes: Int)

  /**
   * Which starts show whole in [room]; [often], [minutes] and [custom] are the buttons' widths. The buttons come before
   * the words. Where one row is all there is, the last minutes go: the heading opens the page that has them all.
   */
  fun starts(often: List<Int>, minutes: List<Int>, custom: Int, sizes: StartsSizes, maxWidth: Int, room: Int): Starts {
    val fixed = minutes + custom
    fun fits(chips: List<Int>, head: StartsHead) =
        linesHeight(lines(chips, sizes.gap, maxWidth).size, sizes.chip, sizes.gap) <= room - sizes.top(head)
    fun favourites(head: StartsHead) = favourites(often, fixed, sizes.gap, maxWidth, sizes.chip, room - sizes.top(head))
    val whole = StartsHead.entries.firstOrNull { fits(fixed, it) }
    if (whole == null) {
      val head = StartsHead.entries.firstOrNull { fits(listOf(custom), it) } ?: StartsHead.NONE
      return Starts(head, 0, (minutes.size downTo 1).firstOrNull { fits(minutes.take(it) + custom, head) } ?: 0)
    }
    if (whole == StartsHead.READY_AND_HINT) {
      val most = favourites(StartsHead.READY)
      return Starts(if (favourites(StartsHead.READY_AND_HINT) == most) whole else StartsHead.READY, most, minutes.size)
    }
    return Starts(whole, favourites(whole), minutes.size)
  }
}
