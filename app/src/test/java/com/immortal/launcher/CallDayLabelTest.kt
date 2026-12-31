/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** Missed calls and messages say which day they came, in Display › Time format. */
class CallDayLabelTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val newYork = TimeZone.getTimeZone("America/New_York")

  private fun ms(at: String): Long = ZonedDateTime.parse(at).toInstant().toEpochMilli()

  private fun label(at: String, now: String, use24: Boolean = false, zone: TimeZone = utc): String =
      CallDayLabel.text(ms(at), WallClockDay.index(ms(now), zone), use24, zone, Locale.US)

  // 2026-12-10 is a Thursday.
  @Test fun eachStepBackInTime() {
    val now = "2026-12-10T18:00:00Z"
    assertEquals("2:14 PM", label("2026-12-10T14:14:00Z", now))
    assertEquals("Yesterday 2:14 PM", label("2026-12-09T14:14:00Z", now))
    assertEquals("Tuesday 2:14 PM", label("2026-12-08T14:14:00Z", now))
    assertEquals("Sunday 2:14 PM", label("2026-12-06T14:14:00Z", now))
    assertEquals("Friday 2:14 PM", label("2026-12-04T14:14:00Z", now))
    assertEquals("The same weekday a week ago is not today's", "Dec 3, 2:14 PM", label("2026-12-03T14:14:00Z", now))
    assertEquals("Nov 19, 2:14 PM", label("2026-11-19T14:14:00Z", now))
  }

  @Test fun followsTheTimeFormat() {
    val now = "2026-12-10T18:00:00Z"
    assertEquals("14:05", label("2026-12-10T14:05:00Z", now, use24 = true))
    assertEquals("Yesterday 14:05", label("2026-12-09T14:05:00Z", now, use24 = true))
    assertEquals("Sunday 14:05", label("2026-12-06T14:05:00Z", now, use24 = true))
    assertEquals("Dec 3, 14:05", label("2026-12-03T14:05:00Z", now, use24 = true))
  }

  @Test fun changesAtMidnightNotAfterADay() {
    val at = "2026-12-09T23:58:00Z"
    assertEquals("11:58 PM", label(at, "2026-12-09T23:59:59Z"))
    assertEquals("Yesterday 11:58 PM", label(at, "2026-12-10T00:00:00Z"))
    assertEquals("Yesterday 11:58 PM", label(at, "2026-12-10T23:59:59Z"))
    assertEquals("Wednesday 11:58 PM", label(at, "2026-12-11T00:00:00Z"))
  }

  /** New York: 8 March 2026 has 23 hours, 1 November 2026 has 25. */
  @Test fun aShortOrLongDayIsStillOneDay() {
    assertEquals("Yesterday 12:30 AM", label("2026-03-08T05:30:00Z", "2026-03-09T04:10:00Z", zone = newYork))
    assertEquals("12:30 AM", label("2026-11-01T04:30:00Z", "2026-11-02T04:50:00Z", zone = newYork))
    assertEquals("Yesterday 12:30 AM", label("2026-11-01T04:30:00Z", "2026-11-02T05:00:00Z", zone = newYork))
  }

  @Test fun countsThroughNewYear() {
    val now = "2027-01-01T09:00:00Z"
    assertEquals("Yesterday 10:00 PM", label("2026-12-31T22:00:00Z", now))
    assertEquals("Wednesday 10:00 PM", label("2026-12-30T22:00:00Z", now))
    assertEquals("Dec 20, 10:00 PM", label("2026-12-20T22:00:00Z", now))
  }

  @Test fun aTimeStillToComeShowsItsDate() {
    val now = "2026-12-10T18:00:00Z"
    assertEquals("Dec 11, 2:14 PM", label("2026-12-11T14:14:00Z", now))
    assertEquals("Later today is only seconds ahead of a clock read once a minute", "6:01 PM", label("2026-12-10T18:01:00Z", now))
  }
}
