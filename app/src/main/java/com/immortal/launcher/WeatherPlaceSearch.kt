/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject

internal sealed interface PlaceSearchResult {
  data class Found(val places: List<WeatherPlace>) : PlaceSearchResult
  /** The service answered: nothing has that name. */
  object NoMatches : PlaceSearchResult
  /** No usable answer: offline, too slow, or the service refused. */
  object Unavailable : PlaceSearchResult
}

/** City search for the weather location, on the shared [PlaceGeocoder] (the forecast's own service). */
internal object WeatherPlaceSearch {
  /** The geocoder answers nothing for a single letter. */
  const val MIN_QUERY = 2

  fun canSearch(query: String): Boolean = query.trim().length >= MIN_QUERY

  /** Blocking. */
  fun search(query: String, language: String, fetch: (String) -> String?): PlaceSearchResult {
    val places = PlaceGeocoder.search(query, language, MIN_QUERY, fetch, WeatherPlace::region, ::place)
    return if (places == null) PlaceSearchResult.Unavailable
    else if (places.isEmpty()) PlaceSearchResult.NoMatches else PlaceSearchResult.Found(places)
  }

  /** Null without a name or real coordinates. */
  fun place(answer: JSONObject): WeatherPlace? {
    val name = answer.optString("name").trim().ifEmpty { return null }
    val label = listOf(name, PlaceGeocoder.area(answer, name)).filter { it.isNotEmpty() }.joinToString(", ")
    return WeatherPlace.parse(WeatherPlace(label, answer.optDouble("latitude"), answer.optDouble("longitude")).encode())
  }
}

/** What the search shows under its button. */
internal sealed interface PlaceSearchState {
  object Idle : PlaceSearchState
  data class Searching(val slow: Boolean = false) : PlaceSearchState
  data class Done(val query: String, val result: PlaceSearchResult) : PlaceSearchState

  val places: List<WeatherPlace>
    get() = ((this as? Done)?.result as? PlaceSearchResult.Found)?.places.orEmpty()

  val message: String?
    get() = when (this) {
      Idle -> null
      is Searching -> if (slow) "Still searching. The connection is slow." else "Searching…"
      is Done -> when (result) {
        is PlaceSearchResult.Found -> null
        PlaceSearchResult.NoMatches ->
          "No places found for “$query”. Check the spelling, or try a larger town nearby."
        PlaceSearchResult.Unavailable ->
          "Couldn’t search right now. Check this Portal’s internet connection, then try again."
      }
    }
}
