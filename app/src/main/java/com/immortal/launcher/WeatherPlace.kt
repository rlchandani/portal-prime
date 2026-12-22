/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/**
 * A place chosen for the weather: its name plus coordinates. Saved and synced as one text value, so a Portal can
 * never hold one city's name with another's coordinates.
 */
internal data class WeatherPlace(val name: String, val lat: Double, val lon: Double) {
  /** The short name the cards show: "Boston" of "Boston, Massachusetts, United States". */
  val city: String get() = name.substringBefore(',').trim()

  /** The rest of [name], to tell places with the same city name apart; empty when there is none. */
  val region: String get() = name.substringAfter(',', "").trim()

  fun encode(): String = "$lat,$lon,$name"

  companion object {
    const val MAX_NAME = 200

    /** [text] from [encode], or null when it is not a real place (also what another Portal sends is checked here). */
    fun parse(text: String): WeatherPlace? {
      val parts = text.split(",", limit = 3)
      if (parts.size != 3) return null
      val lat = parts[0].toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
      val lon = parts[1].toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
      val name = parts[2].trim()
      if (name.length !in 1..MAX_NAME || name.any(Char::isISOControl)) return null
      return WeatherPlace(name, lat, lon).takeIf { it.city.isNotEmpty() }
    }
  }
}

/** Where the chosen place is kept. Empty (the default) means automatic: [Weather] looks the place up itself. */
internal object WeatherPlaceConfig {
  private const val PREFS = "immortal_weather"
  private const val KEY = "chosen_place"

  data class Settings(val location: String = "")

  fun load(c: Context): Settings =
      Settings(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty())

  fun chosen(c: Context): WeatherPlace? = WeatherPlace.parse(load(c).location)

  fun setLocation(c: Context, location: String) =
      c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, location).apply()
}
