/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.ChimeScheduler
import com.immortal.launcher.Weather
import com.immortal.launcher.WeatherPlace
import com.immortal.launcher.WeatherPlaceConfig

/**
 * The weather location (`weather.location`): empty for automatic, else a [WeatherPlace]. A household setting, like the
 * temperature unit: the Portals share one home. It has its own city search instead of a registry row, so it is listed
 * in [SettingsDomains.syncOnly].
 */
internal object WeatherSettings {
  const val LOCATION = "location"

  val domain: SettingsDomain<WeatherPlaceConfig.Settings> =
      SettingsDomain(
          id = "weather",
          title = "Weather",
          load = WeatherPlaceConfig::load,
          specs = listOf(
              StringSpec(LOCATION, "Weather location", get = { it.location }, set = WeatherPlaceConfig::setLocation,
                  applyWhen = { it.isEmpty() || WeatherPlace.parse(it) != null }, scope = SettingScope.HOUSEHOLD),
          ),
          defaults = { WeatherPlaceConfig.Settings() },
          onApplied = { c, _ ->
            Weather.onPlaceChanged(c)
            ChimeScheduler.reschedule(c) // the sunrise and sunset chimes follow the place
          },
      )
}
