/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Which routines the Home card shows (pure, JVM-tested). The card holds [MAX] rows, so the order says what
 * matters now: the running one, today's still to come, today's finished (the latest first), other days, and
 * last the ones that are skipped or switched off. It changes only with [RoutineRun]s, an edit or the minute.
 */
internal object RoutinesCardPick {
  const val MAX = 3

  private enum class Group { RUNNING, TODAY, ENDED, OTHER_DAY, LAST }
  private data class Ranked(val routine: Routine, val group: Group, val key: Long)

  fun pick(routines: List<Routine>, runs: Map<String, RoutineRun>, nowMs: Long): List<Routine> =
      routines.map { rank(it, runs, nowMs) }
          .sortedWith(compareBy<Ranked>({ it.group }, { it.key }, { it.routine.start }))
          .take(MAX).map { it.routine }

  private fun rank(r: Routine, runs: Map<String, RoutineRun>, nowMs: Long): Ranked {
    val today = RoutineDates.day(nowMs)
    val run = runs[r.id]?.takeIf { it.day == today }
    if (run?.status == RunStatus.RUNNING) return Ranked(r, Group.RUNNING, run.startMs)
    if (!r.enabled) return Ranked(r, Group.LAST, Long.MAX_VALUE)
    if (run != null) return Ranked(r, Group.ENDED, -(run.endedAtMs ?: nowMs))
    val next = RoutineSchedule.nextOccurrence(r, runs, nowMs) ?: return Ranked(r, Group.LAST, Long.MAX_VALUE)
    val group = when {
      nextTurnSkipped(r, nowMs) -> Group.LAST
      next.day == today -> Group.TODAY
      else -> Group.OTHER_DAY
    }
    return Ranked(r, group, next.startMs)
  }

  /** The next day this routine would normally run is one the parent ticked as skipped. */
  private fun nextTurnSkipped(r: Routine, nowMs: Long): Boolean {
    val today = RoutineDates.day(nowMs)
    val first = if (RoutineDates.minuteOfDay(nowMs) < r.end) today else today + 1
    val turn = (first until first + 7).firstOrNull { r.days[RoutineDates.weekday(it)] }
    return turn != null && turn in r.skips
  }
}

/** The line under each routine's name on the Home card and on a child's own card (pure, JVM-tested). */
internal object RoutinesCardText {
  const val PICTURE_DP = 48
  const val GAP_DP = 14
  const val STATUS_SP = 20
  const val MIN_STATUS_SP = 16
  private val LONG_DAY = Regex("^(${RoutineDates.DAY_NAMES.joinToString("|")}), ")
  private val DATED_DAY = Regex("^[A-Z][a-z]{2} (?=\\d)")
  private val BEFORE_AM_PM = Regex(" (?=[AP]M$)")

  /** [lines] in the order of the texts, all in one size. */
  data class Fitted(val sp: Int, val lines: List<String>)

  /**
   * One size for all [texts], so that no end, its AM or PM, is cut off in [roomDp]. Where [MIN_STATUS_SP] is still too
   * wide only that text gets shorter ("Wed, 12:45 PM"), and as a last resort it takes a second line for the time.
   */
  fun fit(texts: List<String>, roomDp: Float, fontScale: Float): Fitted {
    fun lines(text: String, sp: Int) = RoutineTakeoverLayout.lines(text, sp, fontScale, roomDp)
    val shown = texts.map { text ->
      listOf(text, shorter(text)).firstOrNull { lines(it, MIN_STATUS_SP) == 1 } ?: shorter(text).replace(BEFORE_AM_PM, "\u00A0")
    }
    val sp = (STATUS_SP downTo MIN_STATUS_SP).firstOrNull { sp ->
      shown.all { lines(it, sp) <= if (lines(it, MIN_STATUS_SP) == 1) 1 else 2 }
    } ?: MIN_STATUS_SP
    return Fitted(sp, shown)
  }

  /** "Wed, 12:45 PM", "16 Nov, 12:45 PM", "Tomorrow 7:15 AM", "Closed 12:45 PM". */
  private fun shorter(text: String): String = text.replace(LONG_DAY) { "${it.groupValues[1].take(3)}, " }
      .replace(DATED_DAY, "").replace("Tomorrow, ", "Tomorrow ").replace(" at ", " ")
}

/**
 * How a row of the Routines list sits, from its width inside the padding (pure, JVM-tested). [stacked]: the pictures
 * have their own line; [buttonBelow]: Start now too, because beside it a long word of the name would break.
 */
internal data class RoutinesListLayout(val stacked: Boolean, val pictures: Int, val buttonBelow: Boolean = false) {
  companion object {
    const val PICTURE_DP = 56
    const val PICTURE_GAP_DP = 6
    const val ROW_GAP_DP = 20
    const val ROW_PADDING_DP = 24
    private const val MAX_PICTURES = 6
    private const val BUTTON_PADDING_DP = 64
    private const val BUTTON_LABEL_SP = 130 // "Start now" at 26 sp
    private const val NAME_MIN_SP = 240 // about 14 letters at 34 sp

    /** Side by side while the name keeps [NAME_MIN_SP]; otherwise the pictures go on their own line. */
    fun of(rowWidthDp: Float, fontScale: Float): RoutinesListLayout {
      val pictures = MAX_PICTURES * (PICTURE_DP + PICTURE_GAP_DP) - PICTURE_GAP_DP
      val button = BUTTON_PADDING_DP + BUTTON_LABEL_SP * fontScale
      val nameRoom = rowWidthDp - pictures - button - 2 * ROW_GAP_DP
      if (nameRoom >= NAME_MIN_SP * fontScale) return RoutinesListLayout(stacked = false, pictures = MAX_PICTURES)
      val fitting = ((rowWidthDp + PICTURE_GAP_DP) / (PICTURE_DP + PICTURE_GAP_DP)).toInt()
      return RoutinesListLayout(stacked = true, pictures = fitting.coerceIn(1, MAX_PICTURES),
          buttonBelow = rowWidthDp - button - ROW_GAP_DP < NAME_MIN_SP * fontScale)
    }
  }
}
