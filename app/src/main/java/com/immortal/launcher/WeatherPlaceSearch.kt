/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.net.URLEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal sealed interface PlaceSearchResult {
  data class Found(val places: List<WeatherPlace>) : PlaceSearchResult
  /** The service answered: nothing has that name. */
  object NoMatches : PlaceSearchResult
  /** No usable answer: offline, too slow, or the service refused. */
  object Unavailable : PlaceSearchResult
}

/** City search for the weather location, on Open-Meteo's keyless geocoder (the forecast's own service). */
internal object WeatherPlaceSearch {
  /** The geocoder answers nothing for a single letter. */
  const val MIN_QUERY = 2
  private const val MAX_QUERY = 100
  private const val MAX_RESULTS = 8
  const val SLOW_AFTER_MS = 3_000L
  const val GIVE_UP_AFTER_MS = 15_000L

  fun canSearch(query: String): Boolean = query.trim().length >= MIN_QUERY

  fun url(name: String, language: String): String =
      "https://geocoding-api.open-meteo.com/v1/search?name=" + URLEncoder.encode(name, "UTF-8") +
          "&count=$MAX_RESULTS&language=" + URLEncoder.encode(language, "UTF-8") + "&format=json"

  /** Blocking. The geocoder knows only plain names, so "Portland, Maine" falls back to "Portland", Maine first. */
  fun search(query: String, language: String, fetch: (String) -> String?): PlaceSearchResult {
    val full = query.trim().take(MAX_QUERY)
    val city = full.substringBefore(',').trim()
    val area = full.substringAfter(',', "").trim()
    for (name in listOf(full, city).filter(::canSearch).distinct()) {
      val body = fetch(url(name, language)) ?: return PlaceSearchResult.Unavailable
      val places = runCatching { parse(body) }.getOrNull() ?: return PlaceSearchResult.Unavailable
      if (places.isNotEmpty()) return PlaceSearchResult.Found(
          if (area.isEmpty()) places else places.sortedByDescending { it.region.contains(area, ignoreCase = true) })
    }
    return PlaceSearchResult.NoMatches
  }

  /** Throws on a body that isn't the geocoder's; entries without a name or coordinates are skipped. */
  fun parse(json: String): List<WeatherPlace> {
    val results = JSONObject(json).optJSONArray("results") ?: return emptyList()
    return (0 until results.length()).mapNotNull { index ->
      val r = results.optJSONObject(index) ?: return@mapNotNull null
      val name = r.optString("name").trim()
      if (name.isEmpty()) return@mapNotNull null
      val label = listOf(name, r.optString("admin1").trim(), r.optString("country").trim())
          .filter { it.isNotEmpty() }.distinct().joinToString(", ")
      WeatherPlace.parse(WeatherPlace(label, r.optDouble("latitude"), r.optDouble("longitude")).encode())
    }.distinct()
  }

  /**
   * [load]'s answer from a worker of [scope]. A blocked request can't be interrupted, so this stops waiting for it
   * instead: [onSlow] after [slowAfterMs], and [PlaceSearchResult.Unavailable] after [giveUpAfterMs].
   */
  suspend fun await(scope: CoroutineScope, slowAfterMs: Long = SLOW_AFTER_MS, giveUpAfterMs: Long = GIVE_UP_AFTER_MS,
      onSlow: () -> Unit, load: () -> PlaceSearchResult): PlaceSearchResult {
    val answer = scope.async(Dispatchers.IO) { runCatching(load).getOrDefault(PlaceSearchResult.Unavailable) }
    try {
      withTimeoutOrNull(slowAfterMs) { answer.await() }?.let { return it }
      onSlow()
      return withTimeoutOrNull(giveUpAfterMs - slowAfterMs) { answer.await() } ?: PlaceSearchResult.Unavailable
    } finally { answer.cancel() }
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
