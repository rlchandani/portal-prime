/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Month" in the week sheet: which days the grid has, their dots, and the day listed under it. */
class CalendarMonthTest {
  private val utc = TimeZone.getTimeZone("UTC")

  /** A Wednesday. */
  private val now = "2026-12-30T10:00:00Z"

  private fun ms(time: String): Long = ZonedDateTime.parse(time).toInstant().toEpochMilli()

  private fun event(start: String, end: String = start, title: String = "Event", allDay: Boolean = false,
      place: String? = null): CalendarFeed.Event = CalendarFeed.Event(ms(start), ms(end), title, allDay, place)

  private fun cells(events: List<CalendarFeed.Event>, at: String = now, zone: TimeZone = utc,
      locale: Locale = Locale.US): List<CalendarMonth.Cell> = CalendarMonth.of(events, ms(at), zone, locale).weeks.flatten()

  /** Only the days with events. */
  private fun counts(events: List<CalendarFeed.Event>, at: String = now, zone: TimeZone = utc): Map<String, Int> =
      cells(events, at, zone).filter { it.events > 0 }.associate { it.date.toString() to it.events }

  private fun day(events: List<CalendarFeed.Event>, picked: String?, at: String = now, zone: TimeZone = utc): CalendarMonth.Day =
      CalendarMonth.day(events, picked?.let { LocalDate.parse(it) }, ms(at), false, zone, Locale.US)

  // --- the grid ---

  @Test fun fiveWeeksFromThisOneOnAcrossTheNewYear() {
    val grid = CalendarMonth.of(emptyList(), ms(now), utc, Locale.US)
    assertEquals(listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"), grid.weekdays)
    assertEquals(List(5) { 7 }, grid.weeks.map { it.size })
    val cells = grid.weeks.flatten()
    assertEquals("2026-12-27" to "2027-01-30", "${cells[0].date}" to "${cells[34].date}")
    assertEquals(listOf("Dec 27", "28", "29", "30", "31", "Jan 1", "2"), grid.weeks[0].map { it.label })
    assertEquals(listOf("2026-12-30"), cells.filter { it.today }.map { "${it.date}" })
    assertEquals(3, cells.count { it.past })
  }

  @Test fun theWeekStartsAsTheRegionDoes() {
    val grid = CalendarMonth.of(emptyList(), ms(now), utc, Locale.UK)
    assertEquals(LocalDate.of(2026, 12, 28), grid.weeks[0][0].date)
    assertEquals(LocalDate.of(2027, 1, 31), grid.weeks[4][6].date)
    assertEquals("Mon", grid.weekdays[0])
  }

  @Test fun passedDaysSayPastAndNotNothing() {
    val finished = event("2026-12-28T09:00:00Z", "2026-12-28T10:00:00Z")
    val cells = cells(listOf(finished))
    assertEquals(listOf("Monday, December 28, past", 0), cells[1].let { listOf(it.spoken, it.events) })
    assertEquals("Today, Wednesday, December 30, no more events", cells[3].spoken)
    assertEquals("Thursday, December 31, no events", cells[4].spoken)
  }

  // --- dots ---

  @Test fun atMostThreeDotsButTheRealNumberIsReadOut() {
    val busy = List(12) { event("2027-01-05T09:00:00Z", "2027-01-05T10:00:00Z") }
    val cell = cells(busy).single { it.events > 0 }
    assertEquals(12, cell.events)
    assertEquals(3, cell.dots)
    assertEquals("Tuesday, January 5, 12 events", cell.spoken)
    assertEquals("Tuesday, January 5, 1 event", cells(busy.take(1)).single { it.events > 0 }.spoken)
  }

  @Test fun anEventOfSeveralDaysHasADotOnEach() {
    val trip = event("2027-01-04T00:00:00Z", "2027-01-07T00:00:00Z", allDay = true)
    assertEquals(mapOf("2027-01-04" to 1, "2027-01-05" to 1, "2027-01-06" to 1), counts(listOf(trip)))
    val night = event("2027-01-04T22:00:00Z", "2027-01-05T02:00:00Z")
    assertEquals(setOf("2027-01-04", "2027-01-05"), counts(listOf(night)).keys)
    val untilMidnight = event("2027-01-04T22:00:00Z", "2027-01-05T00:00:00Z")
    assertEquals(setOf("2027-01-04"), counts(listOf(untilMidnight)).keys)
  }

  @Test fun onlyWhatIsStillToComeAndInsideTheFiveWeeksCounts() {
    val over = event("2026-12-30T08:00:00Z", "2026-12-30T09:00:00Z")
    val sinceMonday = event("2026-12-28T00:00:00Z", "2027-01-01T00:00:00Z", allDay = true)
    val overYesterday = event("2026-12-28T00:00:00Z", "2026-12-30T00:00:00Z", allDay = true)
    val pastTheEnd = event("2027-01-30T00:00:00Z", "2027-02-20T00:00:00Z", allDay = true)
    val tooFar = event("2027-01-31T09:00:00Z")
    assertEquals(mapOf("2026-12-30" to 1, "2026-12-31" to 1, "2027-01-30" to 1),
        counts(listOf(over, sinceMonday, overYesterday, pastTheEnd, tooFar)))
  }

  @Test fun clockChangesMoveNoDot() {
    val zone = TimeZone.getTimeZone("America/Los_Angeles")
    val at = "2026-10-28T12:00:00-07:00"
    // 1 November has 25 hours there.
    val late = event("2026-11-01T23:30:00-08:00", "2026-11-01T23:45:00-08:00")
    val allDay = event("2026-11-01T00:00:00-07:00", "2026-11-02T00:00:00-08:00", allDay = true)
    val next = event("2026-11-02T00:00:00-08:00")
    assertEquals(mapOf("2026-11-01" to 2, "2026-11-02" to 1), counts(listOf(late, allDay, next), at, zone))
    assertEquals(listOf("All-day", "11:30 PM – 11:45 PM"), day(listOf(late, allDay, next), "2026-11-01", at, zone).entries.map { it.time })
  }

  // --- the day under the grid ---

  @Test fun aPickedDayListsItsEventsWithTheWeeksOwnRows() {
    val events = listOf(event("2027-01-05T15:00:00Z", "2027-01-05T16:00:00Z", "Dentist", place = "Town"),
        event("2027-01-04T00:00:00Z", "2027-01-07T00:00:00Z", "Trip", allDay = true),
        event("2027-01-06T09:00:00Z", title = "Next day"), event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z", "Before"))
    val day = day(events, "2027-01-05")
    assertEquals("Tuesday, January 5", day.label)
    assertEquals(listOf("Trip" to "All-day · until Wed", "Dentist" to "3:00 PM – 4:00 PM"), day.entries.map { it.title to it.time })
    assertFalse(day.today)
    assertEquals(emptyList<CalendarWeek.Entry>(), day(events, "2027-01-08").entries)
  }

  /** What the dots promise, the list has. */
  @Test fun everyDayListsAsManyEventsAsItsDotsSay() {
    val events = listOf(event("2026-12-28T09:00:00Z", "2027-01-02T00:00:00Z"), event("2026-12-30T08:00:00Z", "2026-12-30T09:00:00Z"),
        event("2026-12-30T22:00:00Z", "2026-12-31T01:00:00Z"), event("2027-01-10T00:00:00Z"),
        event("2027-01-20T00:00:00Z", "2027-02-20T00:00:00Z", allDay = true), event("2027-01-30T23:59:00Z", "2027-01-31T08:00:00Z"))
    cells(events).filterNot { it.past }.forEach {
      assertEquals("${it.date}", it.events, day(events, "${it.date}").entries.size)
    }
  }

  @Test fun moreThanAHundredEventsSayHowManyMore() {
    val day = day(List(CalendarWeek.MAX_EVENTS + 7) { event("2027-01-05T09:00:00Z", "2027-01-05T10:00:00Z") }, "2027-01-05")
    assertEquals(CalendarWeek.MAX_EVENTS to 7, day.entries.size to day.more)
  }

  @Test fun aPrivateEventIsADotAndOnlyItsTime() {
    val secret = event("2027-01-05T15:00:00Z", "2027-01-05T16:00:00Z", "Private: surprise", place = "Town hall")
    assertEquals(mapOf("2027-01-05" to 1), counts(listOf(secret)))
    val day = day(listOf(secret), "2027-01-05")
    assertEquals(listOf(CalendarWeek.Entry("Private", "3:00 PM – 4:00 PM", null, "Private, 3:00 PM to 4:00 PM")), day.entries)
  }

  @Test fun midnightWithTheSheetOpenMovesOnToTheNewDay() {
    val events = listOf(event("2027-01-02T09:00:00Z", "2027-01-02T10:00:00Z", "Saturday"),
        event("2027-01-03T09:00:00Z", "2027-01-03T10:00:00Z", "Sunday"))
    val before = "2027-01-02T23:59:00Z"
    val after = "2027-01-03T00:00:00Z"
    assertEquals(LocalDate.of(2026, 12, 27), cells(events, before)[0].date)
    assertEquals("a new week begins", LocalDate.of(2027, 1, 3), cells(events, after)[0].date)
    assertEquals("nothing picked", listOf("Sunday"), day(events, null, after).entries.map { it.title })
    val passed = day(events, "2027-01-02", after)
    assertTrue("the picked day is over", passed.today)
    assertEquals("Today, Sunday, January 3", passed.label)
    assertEquals("a later pick stays", LocalDate.of(2027, 1, 9), day(events, "2027-01-09", after).date)
  }

  @Test fun anEmptyFeedHasNoDotsAndNoRows() {
    assertEquals(emptyMap<String, Int>(), counts(emptyList()))
    assertEquals(emptyList<CalendarWeek.Entry>(), day(emptyList(), null).entries)
  }

  /** The owner decides on its look first. Remove this with that decision. */
  @Test fun itIsHeldBack() = assertFalse(CalendarMonth.OFFERED)
}
