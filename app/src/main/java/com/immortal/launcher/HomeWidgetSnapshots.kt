/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The last reading the real Home widgets showed, in memory only, so "Add a widget" previews show
 * real content without starting a fetch of their own (Home UX #4). Publishing never replaces a good
 * reading with a failure; an empty snapshot means "nothing read yet", never "nothing there".
 */
internal object HomeWidgetSnapshots {
  data class WeatherReading(val current: Weather.Current, val today: Weather.DayForecast?)
  data class CalendarReading(val url: String, val rows: List<HomePresentationCalendar.Row>)

  private val weatherState = MutableStateFlow<WeatherReading?>(null)
  private val calendarState = MutableStateFlow<CalendarReading?>(null)
  val weather: StateFlow<WeatherReading?> = weatherState.asStateFlow()
  val calendar: StateFlow<CalendarReading?> = calendarState.asStateFlow()

  /** A failed fetch ([current] null) keeps the last reading; a missing forecast keeps the last day. */
  fun publishWeather(current: Weather.Current?, today: Weather.DayForecast?) {
    if (current == null) return
    weatherState.update { previous -> WeatherReading(current, today ?: previous?.today) }
  }

  /** The weather location changed: the last reading is another city's. */
  fun clearWeather() { weatherState.value = null }

  /** Only a successful read of [url] is published (an unavailable feed keeps the last rows). */
  fun publishCalendar(url: String, rows: List<HomePresentationCalendar.Row>, unavailable: Boolean) {
    if (url.isBlank() || unavailable) return
    calendarState.value = CalendarReading(url, rows)
  }

  /** The calendar rows for [url], or null when none were read for it. */
  fun calendarFor(url: String?, reading: CalendarReading?): List<HomePresentationCalendar.Row>? =
      reading?.takeIf { !url.isNullOrBlank() && it.url == url }?.rows

  internal fun resetForTest() {
    weatherState.value = null
    calendarState.value = null
  }
}
