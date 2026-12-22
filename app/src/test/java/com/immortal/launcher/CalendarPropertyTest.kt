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
import org.junit.Before
import org.junit.Test

/** iCalendar lines with quoted parameters, as Outlook, Exchange and Google write them. */
class CalendarPropertyTest {
  private val home = TimeZone.getDefault()
  @Before fun utc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  @After fun restore() = TimeZone.setDefault(home)

  private fun parse(line: String) = CalendarProperty.parse(line)

  @Test fun plainLinesReadAsEver() {
    assertEquals(CalendarProperty("SUMMARY", emptyMap(), "Dinner: 7; bring \"cake\""), parse("SUMMARY:Dinner: 7; bring \"cake\""))
    assertEquals(CalendarProperty("DTSTART", mapOf("TZID" to "Europe/Paris"), "20260105T090000"),
        parse("DTSTART;tzid=Europe/Paris:20260105T090000"))
    assertEquals(CalendarProperty("DTSTART", mapOf("VALUE" to "DATE"), "20260105"), parse("DTSTART;VALUE=\"DATE\":20260105"))
    assertEquals(CalendarProperty("X", emptyMap(), ""), parse("X:"))
    assertNull(parse("NO VALUE;HERE=1"))
    assertNull(parse("  "))
  }

  @Test fun colonsAndSemicolonsInsideQuotesBelongToTheParameter() {
    assertEquals(CalendarProperty("DTSTART", mapOf("TZID" to "(UTC-08:00) Pacific Time (US & Canada)", "X-A" to "1"), "20260105T090000"),
        parse("DTSTART;TZID=\"(UTC-08:00) Pacific Time (US & Canada)\";X-A=1:20260105T090000"))
    assertEquals(CalendarProperty("LOCATION", mapOf("ALTREP" to "https://maps.example/?a=1;b=2"), "Room 4: North"),
        parse("LOCATION;ALTREP=\"https://maps.example/?a=1;b=2\":Room 4: North"))
  }

  @Test fun aQuoteThatNeverClosesDoesNotSwallowTheLine() {
    assertEquals("20260105T090000", parse("DTSTART;TZID=\"Europe/Paris:20260105T090000")?.value)
  }

  @Test fun anEventWithQuotedAndFoldedParametersIsShown() {
    val ics = listOf("BEGIN:VCALENDAR", "BEGIN:VEVENT", "SUMMARY;LANGUAGE=en-us;ALTREP=\"cid:part1;x\":Swimming les",
        " son", "LOCATION;X-ADDRESS=\"1 Pool", "  Lane; Sprin", " gfield\":Pool: lane 2",
        "DTSTART;TZID=\"America/", "\tNew_York\":20260105T09", " 0000", "DTEND;TZID=\"America/New_York\":20260105T100000",
        "END:VEVENT", "END:VCALENDAR", "").joinToString("\r\n")
    val event = CalendarFeed.parse(ics, Instant.parse("2026-01-01T00:00:00Z").toEpochMilli(), 30, null).single()
    assertEquals("Swimming lesson" to "Pool: lane 2", event.title to event.location)
    assertEquals("2026-01-05T14:00:00Z", Instant.ofEpochMilli(event.startMillis).toString())
    assertEquals("2026-01-05T15:00:00Z", Instant.ofEpochMilli(event.endMillis).toString())
  }
}
