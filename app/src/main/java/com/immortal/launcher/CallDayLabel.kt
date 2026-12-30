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
 * When a missed call or a message came, for lists without day headings: they are kept for 30 days, and "2:14 PM" alone
 * reads as today. Days are counted on the calendar, not in 24 hours. Pure.
 */
internal object CallDayLabel {
  private const val WEEK_DAYS = 6L

  /**
   * "2:14 PM" today, "Yesterday 2:14 PM", "Sunday 2:14 PM" this week, "Dec 3, 2:14 PM" before that, and also for a day
   * still to come (it was saved while the clock was wrong). [today] is [WallClockDay.index] for the same [zone].
   */
  fun text(atMs: Long, today: Long, use24: Boolean, zone: TimeZone = TimeZone.getDefault(), locale: Locale = Locale.getDefault()): String {
    val time = HouseholdClock.time(atMs, use24, zone, locale)
    return when (today - WallClockDay.index(atMs, zone)) {
      0L -> time
      1L -> "Yesterday $time"
      in 2L..WEEK_DAYS -> "${day("EEEE", atMs, zone, locale)} $time"
      else -> "${day("MMM d", atMs, zone, locale)}, $time"
    }
  }

  private fun day(pattern: String, atMs: Long, zone: TimeZone, locale: Locale): String =
      CcDateFormats.formatter(pattern, locale).apply { timeZone = zone }.format(Date(atMs))
}
