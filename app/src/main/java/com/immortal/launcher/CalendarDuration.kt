/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * An event's DURATION (RFC 5545, 3.3.6), which may stand in place of its end. Whole [days] are days of the calendar, so a
 * clock change doesn't move the end; the rest is [millis] of real time.
 */
internal class CalendarDuration private constructor(val days: Int, val millis: Long) {
  companion object {
    private val FORM = Regex(
        "\\+?P(?=[0-9T])(?:([0-9]{1,5})W)?(?:([0-9]{1,5})D)?(?:T(?=[0-9])(?:([0-9]{1,7})H)?(?:([0-9]{1,7})M)?(?:([0-9]{1,8})S)?)?",
        RegexOption.IGNORE_CASE)

    /** Null for anything else, also for a negative length. */
    fun parse(text: String): CalendarDuration? {
      val parts = FORM.matchEntire(text.trim())?.groupValues ?: return null
      fun number(group: Int): Long = parts[group].toLongOrNull() ?: 0L
      return CalendarDuration((number(1) * 7 + number(2)).toInt(), ((number(3) * 60 + number(4)) * 60 + number(5)) * 1000)
    }
  }
}
