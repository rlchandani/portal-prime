/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.SimpleDateFormat
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** An event that began before today and is still on: the time it began at would read as today's. */
internal object BegunEarlier {
  const val NOW = "Now"
  /** From this many days ahead a weekday alone is ambiguous. */
  private const val WEEK_DAYS = 7L

  fun dayStart(nowMs: Long, zone: TimeZone = TimeZone.getDefault()): Long = Calendar.getInstance(zone).apply {
    timeInMillis = nowMs
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
  }.timeInMillis

  /** For an event that isn't over. An all-day one never had a time to misread. */
  fun applies(startMs: Long, allDay: Boolean, dayStartMs: Long): Boolean = !allDay && startMs < dayStartMs

  /** "until 11:00 AM", with the day when that isn't today (midnight tonight still is). [clock] writes a time of day. */
  fun until(endMs: Long, nowMs: Long, zone: TimeZone, locale: Locale, clock: (Long) -> String): String {
    fun date(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone.toZoneId()).toLocalDate()
    fun daysAhead(ms: Long) = ChronoUnit.DAYS.between(date(nowMs), date(ms))
    fun day(pattern: String) = SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(Date(endMs))
    val days = daysAhead(endMs)
    return "until " + when {
      daysAhead(endMs - 1) <= 0L -> ""
      days == 1L -> "tomorrow, "
      days < WEEK_DAYS -> day("EEE ")
      else -> day("MMM d, ")
    } + clock(endMs)
  }
}
