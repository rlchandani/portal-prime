/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Home UX #4: picker previews reuse what the real widgets last read, and a failure never blanks it. */
class HomeWidgetSnapshotsTest {
  @After fun reset() = HomeWidgetSnapshots.resetForTest()

  private val now = Weather.Current(city = "Edmonds", temp = 48, code = 2, feelsLike = 46)
  private val today = Weather.DayForecast("Today", 2, hi = 49, lo = 43)

  @Test fun aReadingIsPublishedAndAFailedFetchKeepsIt() {
    HomeWidgetSnapshots.publishWeather(now, today)
    HomeWidgetSnapshots.publishWeather(null, null)
    assertEquals(HomeWidgetSnapshots.WeatherReading(now, today), HomeWidgetSnapshots.weather.value)
  }

  @Test fun aMissingForecastKeepsTheLastDay() {
    HomeWidgetSnapshots.publishWeather(now, today)
    val later = now.copy(temp = 50)
    HomeWidgetSnapshots.publishWeather(later, null)
    assertEquals(HomeWidgetSnapshots.WeatherReading(later, today), HomeWidgetSnapshots.weather.value)
  }

  @Test fun nothingReadYetIsNull() {
    assertNull(HomeWidgetSnapshots.weather.value)
    assertNull(HomeWidgetSnapshots.calendarFor("https://c/a.ics", HomeWidgetSnapshots.calendar.value))
  }

  @Test fun calendarRowsBelongToTheirFeedAndAnUnavailableReadKeepsTheLastRows() {
    val rows = listOf(HomePresentationCalendar.Row("1", "Dentist", "Today · 3:00 PM"))
    HomeWidgetSnapshots.publishCalendar("https://c/a.ics", rows, unavailable = false)
    HomeWidgetSnapshots.publishCalendar("https://c/a.ics", emptyList(), unavailable = true)
    val reading = HomeWidgetSnapshots.calendar.value
    assertEquals(rows, HomeWidgetSnapshots.calendarFor("https://c/a.ics", reading))
    assertNull(HomeWidgetSnapshots.calendarFor("https://c/other.ics", reading))
    assertNull(HomeWidgetSnapshots.calendarFor(null, reading))
  }

  @Test fun anEmptyCalendarIsARealReading() {
    HomeWidgetSnapshots.publishCalendar("https://c/a.ics", emptyList(), unavailable = false)
    assertEquals(emptyList<HomePresentationCalendar.Row>(),
        HomeWidgetSnapshots.calendarFor("https://c/a.ics", HomeWidgetSnapshots.calendar.value))
  }
}
