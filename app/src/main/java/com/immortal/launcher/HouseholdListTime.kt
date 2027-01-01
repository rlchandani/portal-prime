/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** "6:29 AM" / "yesterday" / "today 7:02 AM" wording for who/when lines. Pure; clock format and zone passed in. */
internal object HouseholdListTime {
  private fun dayStart(ms: Long, zone: TimeZone): Long =
      Calendar.getInstance(zone).apply { timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

  private fun fmt(pattern: String, ms: Long, zone: TimeZone) =
      CcDateFormats.formatter(pattern, Locale.US).apply { timeZone = zone }.format(Date(ms))

  /** Up to this many days back a weekday says which day it was; "Monday" a week later reads as the last one. */
  private const val WEEKDAYS = 6L

  private fun isWeekday(ms: Long, now: Long, zone: TimeZone) =
      WallClockDay.index(now, zone) - WallClockDay.index(ms, zone) <= WEEKDAYS

  /** "Monday" within the week, then "Dec 7", and "Dec 7, 2025" when that was another year. */
  private fun day(ms: Long, now: Long, zone: TimeZone): String = when {
    isWeekday(ms, now, zone) -> fmt("EEEE", ms, zone)
    fmt("yyyy", ms, zone) == fmt("yyyy", now, zone) -> fmt("MMM d", ms, zone)
    else -> fmt("MMM d, yyyy", ms, zone)
  }

  /** Row meta: "just now", "6:29 AM", "yesterday", "Monday", "Dec 7". */
  fun short(ms: Long, now: Long, use24: Boolean, zone: TimeZone = TimeZone.getDefault()): String {
    val today = dayStart(now, zone)
    return when {
      now - ms in 0 until 60_000 -> "just now"
      ms >= today -> HouseholdClock.time(ms, use24, zone, Locale.US)
      ms >= dayStart(today - 1, zone) -> "yesterday"
      else -> day(ms, now, zone)
    }
  }

  /** Details: "just now", "today 7:02 AM", "yesterday 9:10 PM", "Monday 7:14 AM", "Dec 7, 7:14 AM". */
  fun long(ms: Long, now: Long, use24: Boolean, zone: TimeZone = TimeZone.getDefault()): String {
    val today = dayStart(now, zone)
    val time = HouseholdClock.time(ms, use24, zone, Locale.US)
    return when {
      now - ms in 0 until 60_000 -> "just now"
      ms >= today -> "today $time"
      ms >= dayStart(today - 1, zone) -> "yesterday $time"
      else -> day(ms, now, zone) + (if (isWeekday(ms, now, zone)) " " else ", ") + time
    }
  }
}
