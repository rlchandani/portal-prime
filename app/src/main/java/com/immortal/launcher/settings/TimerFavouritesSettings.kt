/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.FeatureRegistry
import com.immortal.launcher.TimerFavouritesConfig

/** Settings › Home Screen › Timers you use often ([TimerFavouritesConfig]). The Timers card follows the saved value by itself. */
internal object TimerFavouritesSettings {
  val domain: SettingsDomain<TimerFavouritesConfig.Settings> =
      SettingsDomain(
          id = "timerfavourites",
          title = "Timers you use often",
          load = TimerFavouritesConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      FeatureRegistry.TIMER_FAVOURITES.title,
                      get = { it.enabled },
                      set = TimerFavouritesConfig::setEnabled,
                      help = "A timer you named and started twice on Home gets its own button on the Timers card, at most three. " +
                          "Touch and hold a button to remove it. The names stay on this Portal; switching this off forgets them.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.TIMER_FAVOURITES),
              ),
          defaults = { TimerFavouritesConfig.Settings() },
      )
}
