/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Moved, cancelled and excluded instances of repeating events, in the shapes the big calendars export them. */
class CalendarExceptionsTest {
  private val home = TimeZone.getDefault()
  @Before fun portalInNewYork() = TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
  @After fun restore() = TimeZone.setDefault(home)

  private val now = "2026-10-01T00:00:00Z"
  private fun starts(feed: String, title: String) = CalendarSamples.starts(CalendarSamples.feed(feed), now, title)
  private fun event(vararg lines: String) = "BEGIN:VEVENT\n" + lines.joinToString("\n") + "\nEND:VEVENT\n"
  private fun series(vararg more: String) = event("UID:s", "SUMMARY:E", "DTSTART;TZID=America/New_York:20261005T200000",
      "RRULE:FREQ=DAILY;COUNT=4", *more)
  private fun shown(events: String, title: String = "E") = CalendarSamples.starts("BEGIN:VCALENDAR\n${events}END:VCALENDAR\n", now, title)
  // 20:00 in New York is already the next day in UTC.
  private val all = (6..9).map { "2026-10-0${it}T00:00:00Z" }

  @Test fun aMovedGoogleInstanceShowsOnceAtItsNewTime() {
    assertEquals(listOf("2026-10-05T20:00:00Z", "2026-10-19T20:00:00Z", "2026-11-02T21:00:00Z"), starts("google-moved", "Piano lesson").take(3))
    assertEquals(listOf("2026-10-13T21:30:00Z"), starts("google-moved", "Piano lesson (moved)"))
    // All-day, moved by a day.
    assertEquals(listOf("2026-10-06T04:00:00Z", "2026-10-20T04:00:00Z", "2026-10-27T04:00:00Z"), starts("google-moved", "Bins out"))
    assertEquals(listOf("2026-10-14T04:00:00Z"), starts("google-moved", "Bins out (late)"))
  }

  @Test fun aMovedOutlookInstanceShowsOnceAtItsNewTime() {
    val weekly = starts("outlook-com", "Weekly stand-up")
    assertEquals(listOf("2026-10-05T16:00:00Z", "2026-10-26T16:00:00Z", "2026-11-02T17:00:00Z"), weekly.take(3))
    assertEquals(listOf("2026-10-20T21:00:00Z"), starts("outlook-com", "Weekly stand-up (moved)"))
  }

  @Test fun exchangeExclusionsInAnotherFormThanTheStartStillCount() {
    // A bare date against a timed event; then a time with a zone against an all-day one.
    assertEquals(listOf("2026-10-28T20:00:00Z", "2026-10-29T20:00:00Z", "2026-10-31T20:00:00Z", "2026-11-01T21:00:00Z", "2026-11-02T21:00:00Z",
        "2026-11-03T21:00:00Z"), starts("exchange", "Budget"))
    assertEquals(listOf("2026-10-19T04:00:00Z", "2026-10-20T04:00:00Z", "2026-10-22T04:00:00Z"), starts("exchange", "On call"))
  }

  @Test fun everyFormOfExclusionNamesTheSameInstance() {
    assertEquals(all, shown(series()))
    listOf("EXDATE;TZID=America/New_York:20261006T200000", "EXDATE:20261007T000000Z", "EXDATE;TZID=Europe/London:20261007T010000",
        "EXDATE;TZID=Eastern Standard Time:20261006T200000", "EXDATE:20261006T200000", "EXDATE;VALUE=DATE:20261006", "EXDATE:20261006").forEach {
      assertEquals(it, all - all[1], shown(series(it)))
      assertEquals(it, all - all[1], shown(series() + event("UID:s", "SUMMARY:Moved", it.replace("EXDATE", "RECURRENCE-ID"), "DTSTART:20261020T120000")))
    }
  }

  @Test fun aCancelledInstanceDisappears() =
      assertEquals(all - all[2], shown(event("UID:s", "STATUS:CANCELLED", "RECURRENCE-ID:20261008T000000Z", "DTSTART:20261008T000000Z") + series()))

  @Test fun onlyTheSeriesItBelongsToIsChanged() {
    val other = event("UID:t", "SUMMARY:Moved", "RECURRENCE-ID:20261007T000000Z", "DTSTART:20261020T120000Z")
    assertEquals(all, shown(series() + other))
    assertEquals("an instance without its series is shown", listOf("2026-10-20T12:00:00Z"), shown(other, "Moved"))
    // iCloud's alarms carry a UID of their own.
    val alarm = arrayOf("BEGIN:VALARM", "UID:t", "TRIGGER:-PT15M", "END:VALARM")
    assertEquals(all, shown(series(*alarm) + other))
    assertEquals(all - all[1], shown(series(*alarm) + other.replace("UID:t", "UID:s")))
  }

  @Test fun anUnreadableInstanceChangesNothing() {
    val shown = shown(series("EXDATE:soon", "EXDATE;VALUE=DATE:20261399") + event("UID:s", "SUMMARY:Moved", "RECURRENCE-ID:never", "DTSTART:20261020T120000Z"))
    assertEquals(all, shown)
    assertTrue(CalendarExceptions.replacedInstances(listOf("RECURRENCE-ID:20261007"), CalendarWork {}).isEmpty())
  }
}
