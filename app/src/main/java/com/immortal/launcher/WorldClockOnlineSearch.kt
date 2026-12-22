/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.net.URLEncoder
import org.json.JSONObject

/**
 * The world clock's search for places too small for [WorldClockDirectory], on Open-Meteo's keyless geocoder (which
 * also answers with each place's time zone). Asked only when someone taps "Search online".
 */
internal object WorldClockOnlineSearch {
  private const val MAX_QUERY = 100
  const val MAX_RESULTS = 10
  /** Ten places are about 5 KB. */
  const val MAX_REPLY_BYTES = 64 * 1024
  const val MAX_AREA = 80

  sealed interface Result {
    /** Empty when the service answered but knows no such place. */
    data class Found(val places: List<WorldClockPlace>) : Result
    /** No usable answer: offline, too slow, or the service refused. */
    data object Unavailable : Result
  }

  private fun url(name: String, language: String): String =
      "https://geocoding-api.open-meteo.com/v1/search?name=" + URLEncoder.encode(name, "UTF-8") +
          "&count=$MAX_RESULTS&language=" + URLEncoder.encode(language, "UTF-8") + "&format=json"

  /** Blocking. The geocoder matches plain names only, so "Portland, Maine" is asked again as "Portland". */
  fun search(query: String, language: String, directory: WorldClockDirectory, fetch: (String) -> String?): Result {
    val full = query.trim().take(MAX_QUERY)
    val area = full.substringAfter(',', "").trim()
    for (name in listOf(full, full.substringBefore(',').trim()).filter { it.isNotEmpty() }.distinct()) {
      val body = fetch(url(name, language)) ?: return Result.Unavailable
      val places = runCatching { parse(body, directory) }.getOrNull() ?: return Result.Unavailable
      if (places.isNotEmpty()) return Result.Found(
          if (area.isEmpty()) places else places.sortedByDescending { it.area.contains(area, ignoreCase = true) })
    }
    return Result.Found(emptyList())
  }

  /** Throws on a body that isn't the geocoder's; places whose zone nobody here has rules for are left out. */
  fun parse(json: String, directory: WorldClockDirectory): List<WorldClockPlace> {
    val results = JSONObject(json).optJSONArray("results") ?: return emptyList()
    return (0 until minOf(results.length(), MAX_RESULTS)).mapNotNull { index ->
      val r = results.optJSONObject(index) ?: return@mapNotNull null
      val city = WorldClocks.cleanName(r.optString("name")) ?: return@mapNotNull null
      val zone = directory.deviceZone(r.optString("timezone")) ?: return@mapNotNull null
      val area = listOf(r.optString("admin1").trim(), r.optString("country").trim())
          .filter { it.isNotEmpty() && it != city }.distinct().joinToString(", ")
          .take(MAX_AREA).dropLastWhile(Char::isHighSurrogate)
      WorldClockPlace(city, area, zone)
    }.distinct()
  }
}
