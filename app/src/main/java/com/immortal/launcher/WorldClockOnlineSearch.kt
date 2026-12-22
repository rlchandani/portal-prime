/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The world clock's search for places too small for [WorldClockDirectory], on the shared [PlaceGeocoder] (which also
 * answers with each place's time zone). Asked only when someone taps "Search online".
 */
internal object WorldClockOnlineSearch {
  const val MAX_AREA = 80

  sealed interface Result {
    /** Empty when the service answered but knows no such place. */
    data class Found(val places: List<WorldClockPlace>) : Result
    /** No usable answer: offline, too slow, or the service refused. */
    data object Unavailable : Result
  }

  /** Blocking. */
  fun search(query: String, language: String, directory: WorldClockDirectory, fetch: (String) -> String?): Result =
      PlaceGeocoder.search(query, language, minLength = 1, fetch, WorldClockPlace::area) { place(it, directory) }
          ?.let(Result::Found) ?: Result.Unavailable

  /** Null for a place whose zone nobody here has rules for. */
  fun place(answer: org.json.JSONObject, directory: WorldClockDirectory): WorldClockPlace? {
    val city = WorldClocks.cleanName(answer.optString("name")) ?: return null
    val zone = directory.deviceZone(answer.optString("timezone")) ?: return null
    return WorldClockPlace(city, PlaceGeocoder.area(answer, city).take(MAX_AREA).dropLastWhile(Char::isHighSurrogate), zone)
  }
}
