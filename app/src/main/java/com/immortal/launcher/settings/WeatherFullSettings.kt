/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.FeatureRegistry
import com.immortal.launcher.WeatherFullConfig

/** Settings › Widgets › Weather › Weather in full ([WeatherFullConfig]). Home follows the saved value by itself. */
internal object WeatherFullSettings {
  val domain: SettingsDomain<WeatherFullConfig.Settings> =
      SettingsDomain(
          id = "weatherfull",
          title = "Weather in full",
          load = WeatherFullConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      FeatureRegistry.WEATHER_FULL.title,
                      get = { it.enabled },
                      set = WeatherFullConfig::setEnabled,
                      help = "Tap the Weather card on Home to see 7 days with their chance of rain, and the next " +
                          "12 hours. It uses the forecast the card already has. Off, a tap does nothing.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.WEATHER_FULL),
              ),
          defaults = { WeatherFullConfig.Settings() },
      )
}
