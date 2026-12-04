/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Home Assistant's weather conditions in plain words for the Control Center header ("72° · Partly cloudy",
 * not "partlycloudy"). Pure (CcWeatherTextTest). Unknown states fall back to a tidied version of the raw one.
 */
internal object CcWeatherText {
  private val NAMES = mapOf(
      "clear-night" to "Clear", "cloudy" to "Cloudy", "exceptional" to "Severe weather", "fog" to "Fog",
      "hail" to "Hail", "lightning" to "Thunderstorms", "lightning-rainy" to "Thunderstorms", "partlycloudy" to "Partly cloudy",
      "pouring" to "Heavy rain", "rainy" to "Rain", "snowy" to "Snow", "snowy-rainy" to "Sleet", "sunny" to "Sunny",
      "windy" to "Windy", "windy-variant" to "Windy",
  )

  fun label(state: String?): String? {
    val raw = state?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "unknown" && it != "unavailable" } ?: return null
    NAMES[raw]?.let { return it }
    return raw.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }
  }
}
