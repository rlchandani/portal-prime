/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A time of day in the household's own format. Pure: callers pass `ImmortalSettings.use24HourClock`
 * ([rememberUse24HourClock] in a composable), never the device's or the language's own habit.
 */
internal object HouseholdClock {
  fun pattern(use24: Boolean): String = if (use24) "HH:mm" else "h:mm a"

  /** "7:05 PM" or "19:05". */
  fun time(atMs: Long, use24: Boolean, zone: TimeZone = TimeZone.getDefault(), locale: Locale = Locale.getDefault()): String =
      format(pattern(use24), atMs, zone, locale)

  /** "Fri 7:05 PM" or "Fri 19:05". */
  fun dayAndTime(atMs: Long, use24: Boolean, zone: TimeZone = TimeZone.getDefault(), locale: Locale = Locale.getDefault()): String =
      format("EEE " + pattern(use24), atMs, zone, locale)

  /** A big wall clock, which has no AM/PM and no leading zero: "7:05" or "19:05". */
  fun face(atMs: Long, use24: Boolean, zone: TimeZone = TimeZone.getDefault(), locale: Locale = Locale.getDefault()): String =
      format(if (use24) "H:mm" else "h:mm", atMs, zone, locale)

  /** A saved minute of the day (quiet hours), in the same style as [time]. */
  fun minuteOfDay(minute: Int, use24: Boolean, locale: Locale = Locale.getDefault()): String =
      time(minute * MS_PER_MINUTE, use24, TimeZone.getTimeZone("UTC"), locale)

  private const val MS_PER_MINUTE = 60_000L

  private fun format(pattern: String, atMs: Long, zone: TimeZone, locale: Locale): String =
      CcDateFormats.formatter(pattern, locale).apply { timeZone = zone }.format(Date(atMs)) // reused: a new one costs ~0.5 ms
}
