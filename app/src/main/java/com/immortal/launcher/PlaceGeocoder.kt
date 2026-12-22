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

/**
 * Place search by name on Open-Meteo's keyless geocoder, shared by the weather location ([WeatherPlaceSearch]) and the
 * world clock ([WorldClockOnlineSearch]); each reads what it needs from an answer. Null always means "no usable answer".
 */
internal object PlaceGeocoder {
  const val MAX_RESULTS = 8
  /** Eight places are about 4 KB. */
  const val MAX_REPLY_BYTES = 64 * 1024
  private const val MAX_QUERY = 100
  private const val READ_TIMEOUT_MS = 8_000
  const val SLOW_AFTER_MS = 3_000L
  const val GIVE_UP_AFTER_MS = 15_000L

  fun url(name: String, language: String): String =
      "https://geocoding-api.open-meteo.com/v1/search?name=" + URLEncoder.encode(name, "UTF-8") +
          "&count=$MAX_RESULTS&language=" + URLEncoder.encode(language, "UTF-8") + "&format=json"

  /** Blocking. */
  fun fetch(url: String): String? = Http.getString(url, readTimeoutMs = READ_TIMEOUT_MS, maxBytes = MAX_REPLY_BYTES)

  /**
   * Blocking. The geocoder knows only plain names, so "Portland, Maine" is asked again as "Portland", with the places
   * whose [area] says Maine first. Names shorter than [minLength] are not asked.
   */
  fun <T : Any> search(query: String, language: String, minLength: Int, fetch: (String) -> String?, area: (T) -> String,
      read: (JSONObject) -> T?): List<T>? {
    val full = query.trim().take(MAX_QUERY)
    val wanted = full.substringAfter(',', "").trim()
    for (name in listOf(full, full.substringBefore(',').trim()).filter { it.length >= minLength }.distinct()) {
      val body = fetch(url(name, language)) ?: return null
      val places = runCatching { parse(body, read) }.getOrNull() ?: return null
      if (places.isNotEmpty()) return if (wanted.isEmpty()) places
          else places.sortedByDescending { area(it).contains(wanted, ignoreCase = true) }
    }
    return emptyList()
  }

  /** Throws on a body that isn't the geocoder's; entries [read] refuses are skipped. */
  fun <T : Any> parse(json: String, read: (JSONObject) -> T?): List<T> {
    val results = JSONObject(json).optJSONArray("results") ?: return emptyList()
    return (0 until minOf(results.length(), MAX_RESULTS)).mapNotNull { results.optJSONObject(it)?.let(read) }.distinct()
  }

  /** "Massachusetts, United States", without repeating the place's own [name] (Tokyo, Tokyo, Japan). */
  fun area(place: JSONObject, name: String): String =
      listOf(place.optString("admin1").trim(), place.optString("country").trim())
          .filter { it.isNotEmpty() && it != name }.distinct().joinToString(", ")

  /**
   * [load]'s answer from a worker of [scope]. A blocked request can't be interrupted, so this stops waiting for it
   * instead: [onSlow] after [slowAfterMs], and null after [giveUpAfterMs].
   */
  suspend fun <T : Any> await(scope: CoroutineScope, slowAfterMs: Long = SLOW_AFTER_MS,
      giveUpAfterMs: Long = GIVE_UP_AFTER_MS, onSlow: () -> Unit, load: () -> T?): T? {
    val answer = scope.async(Dispatchers.IO) { runCatching(load) }
    try {
      withTimeoutOrNull(slowAfterMs) { answer.await() }?.let { return it.getOrNull() }
      onSlow()
      return withTimeoutOrNull(giveUpAfterMs - slowAfterMs) { answer.await() }?.getOrNull()
    } finally { answer.cancel() }
  }
}
