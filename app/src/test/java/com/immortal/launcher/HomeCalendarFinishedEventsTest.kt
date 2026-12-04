package com.immortal.launcher

import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Home Calendar lists what is still to come: today's finished events drop off. */
class HomeCalendarFinishedEventsTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private fun ms(time: String) = ZonedDateTime.parse(time).toInstant().toEpochMilli()
  private fun event(start: String, end: String, title: String, allDay: Boolean = false) =
      CalendarFeed.Event(ms(start), ms(end), title, allDay)
  private fun titles(events: List<CalendarFeed.Event>, now: String) =
      HomePresentationCalendar.prepare(events, ms(now), true, utc, Locale.US).map { it.title }

  @Test fun finishedEventEarlierTodayIsNotListed() {
    val breakfast = event("2026-12-04T08:00:00Z", "2026-12-04T09:00:00Z", "Breakfast")
    val dinner = event("2026-12-04T19:00:00Z", "2026-12-04T20:00:00Z", "Dinner")
    assertEquals(listOf("Dinner"), titles(listOf(breakfast, dinner), "2026-12-04T12:00:00Z"))
  }

  @Test fun inProgressAndAllDayEventsStay() {
    val meeting = event("2026-12-04T11:00:00Z", "2026-12-04T13:00:00Z", "Meeting")
    val holiday = event("2026-12-04T00:00:00Z", "2026-12-05T00:00:00Z", "Holiday", allDay = true)
    assertEquals(listOf("Holiday", "Meeting"), titles(listOf(meeting, holiday), "2026-12-04T12:00:00Z"))
  }

  @Test fun zeroLengthEventStaysUntilItsStartPasses() {
    val reminder = event("2026-12-04T12:00:00Z", "2026-12-04T12:00:00Z", "Call")
    assertEquals(listOf("Call"), titles(listOf(reminder), "2026-12-04T12:00:00Z"))
    assertEquals(emptyList<String>(), titles(listOf(reminder), "2026-12-04T12:00:01Z"))
  }
}
