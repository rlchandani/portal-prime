/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil

/** What one digital clock says. [marker] is AM/PM, empty in 24-hour time. */
internal data class DigitalClockFace(val name: String, val time: String, val marker: String, val day: String) {
  val spoken: String get() = "$name, ${"$time $marker".trim()}, $day"
}

/** [there] is the clock's zone from [ZoneTimes.at] (null: unknown, so no time is claimed), [here] the Portal's own. */
internal fun digitalClockFace(now: Date, clock: WorldClock, there: TimeZone?, here: TimeZone, use24: Boolean,
    locale: Locale): DigitalClockFace {
  val zone = there ?: return DigitalClockFace(clock.label, NO_TIME, "", "Unknown zone")
  fun text(pattern: String) = SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(now)
  return DigitalClockFace(clock.label, text(if (use24) "HH:mm" else "h:mm"), if (use24) "" else text("a"),
      WorldClocks.day(now, zone, here))
}

/** How much height each line of one clock takes at scale 1, in dp at font scale 1. The widget measures it: fonts differ. */
internal data class DigitalClockLines(val time: Float = DigitalWorldClockLayout.TIME_LINE, val name: Float = DigitalWorldClockLayout.NAME_LINE,
    val day: Float = DigitalWorldClockLayout.DAY_LINE) {
  val compact: Float get() = time + DigitalWorldClockLayout.NAME_GAP + name
  val full: Float get() = compact + day
}

/**
 * How the Digital world clock fills its slot: [shown] clocks in [columns] × [rows], every size multiplied by [scale],
 * with the day line when [showDay]. The arrangement with the largest type wins, so a wide card puts clocks side by
 * side and a tall one stacks them. Pure; sizes are dp at font scale 1.
 */
internal data class DigitalWorldClockLayout(val columns: Int, val rows: Int, val shown: Int, val scale: Float, val showDay: Boolean) {
  companion object {
    // One clock at scale 1: "12:59 PM" in 48/22 sp over a 22 sp name and a 20 sp day.
    const val WIDTH = 176f
    const val TIME_LINE = 52f
    const val NAME_LINE = 28f
    const val DAY_LINE = 26f
    const val NAME_GAP = 2f
    const val GAP_DP = 24f
    const val FOOTER_LINE = 24f
    /** Each line, gap and row is rounded to whole pixels; without this the last line, the day, would pay for it. */
    private const val ROUNDING_DP = 5f
    private const val FOOTER_GAP = 8f
    /** Below this a card shows fewer clocks and counts the rest. */
    private const val MIN_SCALE = .7f
    private const val MAX_SCALE = 4f
    /** The day line goes before the time gets smaller than this. */
    private const val DAY_MIN_SCALE = .85f
    private const val SAME_SCALE = .01f
    private val EMPTY = DigitalWorldClockLayout(0, 0, 0, 1f, false)

    fun footerHeight(fontScale: Float): Float = FOOTER_LINE * fontScale + FOOTER_GAP

    fun of(widthDp: Float, heightDp: Float, total: Int, fontScale: Float,
        lines: DigitalClockLines = DigitalClockLines()): DigitalWorldClockLayout {
      if (total <= 0 || listOf(widthDp, heightDp, fontScale).any { !it.isFinite() || it <= 0f }) return EMPTY
      for (count in minOf(total, WorldClocks.ON_WIDGET) downTo 1) {
        val height = heightDp - if (total > count) footerHeight(fontScale) else 0f
        val best = (1..count).map { arranged(it, count, widthDp, height, fontScale, lines) }.reduce(::better)
        if (best.scale >= MIN_SCALE || (count == 1 && best.scale > 0f)) return best
      }
      return EMPTY
    }

    private fun arranged(columns: Int, count: Int, width: Float, height: Float, fontScale: Float,
        lines: DigitalClockLines): DigitalWorldClockLayout {
      val rows = ceil(count / columns.toFloat()).toInt()
      val across = (width - GAP_DP * (columns - 1)) / columns / (WIDTH * fontScale)
      val cellHeight = ((height - GAP_DP * (rows - 1)) / rows - ROUNDING_DP) / fontScale
      val full = minOf(across, cellHeight / lines.full, MAX_SCALE)
      val compact = minOf(across, cellHeight / lines.compact, MAX_SCALE)
      val showDay = full >= DAY_MIN_SCALE || full >= compact
      return DigitalWorldClockLayout(columns, rows, count, if (showDay) full else compact, showDay)
    }

    /** Larger type; at the same size the one that keeps the day, then the fuller one (fewer columns). */
    private fun better(a: DigitalWorldClockLayout, b: DigitalWorldClockLayout): DigitalWorldClockLayout = when {
      abs(a.scale - b.scale) > SAME_SCALE -> if (a.scale > b.scale) a else b
      a.showDay != b.showDay -> if (a.showDay) a else b
      else -> a
    }
  }
}
