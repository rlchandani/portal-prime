/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.FeatureRegistry
import com.immortal.launcher.TomorrowCardConfig

/** Settings › Home Screen › Tomorrow card in the evening ([TomorrowCardConfig]). Home follows the saved value by itself. */
internal object TomorrowCardSettings {
  val domain: SettingsDomain<TomorrowCardConfig.Settings> =
      SettingsDomain(
          id = "tomorrowcard",
          title = "Tomorrow card in the evening",
          load = TomorrowCardConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      FeatureRegistry.TOMORROW_CARD.title,
                      get = { it.enabled },
                      set = TomorrowCardConfig::setEnabled,
                      help = "From 6 to 11 in the evening Home shows a Tomorrow card. Tap it for tomorrow's events, " +
                          "weather and first alarm. Hidden while guests are here.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.TOMORROW_CARD),
              ),
          defaults = { TomorrowCardConfig.Settings() },
      )
}
