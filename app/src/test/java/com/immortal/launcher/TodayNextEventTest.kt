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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** The one event of the Today card and the split screen: today's appointment before what lasts for days. */
class TodayNextEventTest {
  private val utc = TimeZone.getTimeZone("UTC")

  private fun ms(time: String): Long = ZonedDateTime.parse(time).toInstant().toEpochMilli()

  private fun event(title: String, start: String, end: String, allDay: Boolean = false): CalendarFeed.Event =
      CalendarFeed.Event(ms(start), ms(end), title, allDay)

  /** Monday to Friday. Today is Wednesday 30 December 2026. */
  private val holiday = event("Holiday week", "2026-12-28T00:00:00Z", "2027-01-02T00:00:00Z", allDay = true)
  private val course = event("Course", "2026-12-28T09:00:00Z", "2027-01-01T17:00:00Z")
  private val dentist = event("Dentist", "2026-12-30T15:00:00Z", "2026-12-30T16:00:00Z")
  private val tomorrow = event("Swim", "2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z")

  private fun card(at: String, vararg events: CalendarFeed.Event): String? =
      prepareTodayCalendarState("https://example.test/calendar.ics", CalendarFeed.Result(events.toList()), ms(at), true, utc,
          Locale.US).event?.title

  private fun split(at: String, vararg events: CalendarFeed.Event): String? =
      SplitGlancePanel.nextEvent(events.toList(), ms(at), utc)?.title

  @Test fun todaysAppointmentComesBeforeAnAllDayWeek() {
    val events = arrayOf(holiday, dentist, tomorrow)
    assertEquals("Dentist", card("2026-12-30T08:00:00Z", *events))
    assertEquals("while it is on", "Dentist", card("2026-12-30T15:59:59Z", *events))
    assertEquals("over, at the minute", "Holiday week", card("2026-12-30T16:00:00Z", *events))
    assertEquals("the split screen has a time to show, or the next one", "Swim", split("2026-12-30T16:00:00Z", *events))
  }

  @Test fun todaysAppointmentComesBeforeATimedWeek() {
    val events = arrayOf(course, dentist, tomorrow)
    for ((at, title) in listOf("2026-12-30T08:00:00Z" to "Dentist", "2026-12-30T15:30:00Z" to "Dentist",
        "2026-12-30T16:00:00Z" to "Course")) {
      assertEquals(at, title, card(at, *events))
      assertEquals(at, title, split(at, *events))
    }
  }

  @Test fun tomorrowsAppointmentWaitsForMidnight() {
    assertEquals("Holiday week", card("2026-12-30T23:59:59Z", holiday, tomorrow))
    assertEquals("Swim", card("2026-12-31T00:00:00Z", holiday, tomorrow))
    assertEquals("Course", split("2026-12-30T23:59:59Z", course, tomorrow))
    assertEquals("Swim", split("2026-12-31T00:00:00Z", course, tomorrow))
  }

  @Test fun aloneEachOfThemIsShown() {
    assertEquals("Holiday week", card("2026-12-30T08:00:00Z", holiday))
    assertNull(split("2026-12-30T08:00:00Z", holiday))
    assertEquals("Swim", card("2026-12-30T08:00:00Z", tomorrow))
    assertEquals("Swim", split("2026-12-30T08:00:00Z", tomorrow))
    assertNull(card("2027-01-02T00:00:00Z", holiday, dentist))
  }

  @Test fun ofTwoAtOnceTheOneThatBeganLast() {
    val work = event("Work", "2026-12-30T09:00:00Z", "2026-12-30T17:00:00Z")
    assertEquals("Work", card("2026-12-30T14:59:00Z", work, dentist))
    assertEquals("Dentist", card("2026-12-30T15:00:00Z", work, dentist))
    assertEquals("Work", card("2026-12-30T16:00:00Z", work, dentist))
    val birthday = event("Birthday", "2026-12-30T00:00:00Z", "2026-12-31T00:00:00Z", allDay = true)
    assertEquals("Birthday", card("2026-12-30T08:00:00Z", holiday, birthday))
  }

  @Test fun aLongEventIsNewsUntilItHasBegun() {
    val trip = event("Trip", "2026-12-30T14:00:00Z", "2027-01-03T12:00:00Z")
    assertEquals("Trip", card("2026-12-30T13:59:00Z", trip, dentist))
    assertEquals("Dentist", card("2026-12-30T14:00:00Z", trip, dentist))
    assertEquals("Trip", card("2026-12-30T16:00:00Z", trip, dentist))
  }

  @Test fun aNightIsAnAppointmentAndAWholeDayIsNot() {
    val night = event("Night shift", "2026-12-29T22:00:00Z", "2026-12-30T21:59:00Z")
    assertEquals("Night shift", card("2026-12-30T08:00:00Z", night, dentist))
    val day = event("Full day", "2026-12-29T22:00:00Z", "2026-12-30T22:00:00Z")
    assertEquals("Dentist", card("2026-12-30T08:00:00Z", day, dentist))
  }

  /** Los Angeles, 1 November 2026: a day of 25 hours. */
  @Test fun todayEndsAtTheLocalMidnight() {
    val zone = TimeZone.getTimeZone("America/Los_Angeles")
    val week = event("Week", "2026-10-30T09:00:00-07:00", "2026-11-05T09:00:00-08:00")
    val late = event("Late", "2026-11-01T23:30:00-08:00", "2026-11-01T23:45:00-08:00")
    val monday = event("Monday", "2026-11-02T00:00:00-08:00", "2026-11-02T01:00:00-08:00")
    val now = ms("2026-11-01T00:00:00-07:00")
    assertEquals("Late", TodayNextEvent.of(listOf(week, monday, late), now, zone)?.title)
    assertEquals("Week", TodayNextEvent.of(listOf(week, monday), now, zone)?.title)
  }

  @Test fun aPrivateAppointmentIsChosenTooAndStaysCovered() {
    val secret = dentist.copy(title = "Private: surprise", location = "Town hall")
    val state = prepareTodayCalendarState("https://example.test/calendar.ics", CalendarFeed.Result(listOf(holiday, secret)),
        ms("2026-12-30T08:00:00Z"), true, utc, Locale.US)
    assertEquals("Private" to "Today · 15:00", state.event?.title to state.kicker)
    assertFalse("surprise" in "$state" || "Town hall" in "$state")
  }
}
