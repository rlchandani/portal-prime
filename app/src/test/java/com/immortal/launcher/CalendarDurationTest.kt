/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.Instant
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Events that give their length instead of their end. */
class CalendarDurationTest {
  private val zoneBefore = TimeZone.getDefault()

  @Before fun newYork() = TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
  @After fun restore() = TimeZone.setDefault(zoneBefore)

  private fun utc(time: String) = Instant.parse(time).toEpochMilli()

  private fun feed(vararg lines: String) = (listOf("BEGIN:VCALENDAR", "BEGIN:VEVENT", "SUMMARY:Match") + lines +
      listOf("END:VEVENT", "END:VCALENDAR")).joinToString("\r\n")

  private fun at(ics: String, time: String) = CalendarFeed.window(CalendarFeed.parse(ics, utc(time)), CalendarFeed.RANGE_DAY, utc(time))

  @Test fun aMatchOfTwoHoursIsThereUntilItIsOver() {
    val match = feed("DTSTART:20261117T150000Z", "DURATION:PT2H")
    assertEquals(utc("2026-11-17T17:00:00Z"), at(match, "2026-11-17T14:00:00Z").single().endMillis)
    assertEquals(listOf("Match"), at(match, "2026-11-17T16:00:00Z").map { it.title })
    assertTrue(at(match, "2026-11-17T17:00:00Z").isEmpty())
  }

  @Test fun aCampOfFiveDaysCoversFiveDates() {
    val camp = feed("DTSTART;VALUE=DATE:20261102", "DURATION:P5D")
    val event = at(camp, "2026-11-06T17:00:00Z").single()
    assertTrue(event.allDay)
    assertEquals("midnight after the fifth day", utc("2026-11-07T05:00:00Z"), event.endMillis)
    assertTrue(at(camp, "2026-11-07T05:00:00Z").isEmpty())
  }

  @Test fun daysAreOfTheCalendarAndHoursOfTheClock() {
    // The night to 8 March 2026 has one hour less.
    val start = "DTSTART;TZID=America/New_York:20260307T120000"
    fun end(length: String) = CalendarFeed.parse(feed(start, "DURATION:$length"), utc("2026-03-07T05:00:00Z")).single().endMillis
    assertEquals(utc("2026-03-08T16:00:00Z"), end("P1D"))
    assertEquals(utc("2026-03-08T17:00:00Z"), end("PT24H"))
    assertEquals(utc("2026-03-14T16:00:00Z"), end("P1W"))
    assertEquals(utc("2026-03-08T17:30:00Z"), end("P1DT1H30M"))
  }

  @Test fun everyDayOfARepeatedEventHasTheLength() {
    val night = feed("DTSTART;TZID=America/New_York:20260306T220000", "RRULE:FREQ=DAILY;COUNT=3", "DURATION:P1DT2H")
    val rows = CalendarFeed.parse(night, utc("2026-03-08T12:00:00Z"))
    assertEquals(listOf("2026-03-09T04:00:00Z", "2026-03-10T04:00:00Z").map(::utc), rows.map { it.endMillis })
  }

  @Test fun theEndCountsWhenBothAreThereAndAnAlarmsLengthNever() {
    val start = "DTSTART:20261117T150000Z"
    val now = utc("2026-11-17T14:00:00Z")
    fun end(vararg lines: String) = CalendarFeed.parse(feed(start, *lines), now).single().endMillis
    assertEquals(utc("2026-11-17T16:00:00Z"), end("DTEND:20261117T160000Z", "DURATION:PT5H"))
    assertEquals(utc("2026-11-17T17:00:00Z"),
        end("DURATION:PT2H", "BEGIN:VALARM", "ACTION:AUDIO", "TRIGGER:-PT15M", "REPEAT:2", "DURATION:PT9H", "END:VALARM"))
    assertEquals("no length of its own", utc("2026-11-17T15:00:00Z"),
        end("BEGIN:VALARM", "ACTION:AUDIO", "TRIGGER:-PT15M", "REPEAT:2", "DURATION:PT9H", "END:VALARM"))
  }

  @Test fun anUnreadableLengthIsAsNone() {
    for (bad in listOf("", "P", "PT", "P1", "2H", "-PT2H", "PT2H junk", "P123456789D", "P1DT")) {
      assertNull(bad, CalendarDuration.parse(bad))
      assertEquals(bad, utc("2026-11-17T15:00:00Z"),
          CalendarFeed.parse(feed("DTSTART:20261117T150000Z", "DURATION:$bad"), utc("2026-11-17T14:00:00Z")).single().endMillis)
    }
  }
}
