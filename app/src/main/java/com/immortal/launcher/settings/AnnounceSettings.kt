/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.AnnounceConfig
import com.immortal.launcher.FeatureRegistry
import com.immortal.launcher.SpokenAnnouncements

/** Settings › Sounds › Announcements ([AnnounceConfig]). */
internal object AnnounceSettings {
  val domain: SettingsDomain<AnnounceConfig.Settings> =
      SettingsDomain(
          id = "announce",
          title = "Announcements",
          load = AnnounceConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "spoken",
                      FeatureRegistry.SPOKEN_ANNOUNCEMENTS.title,
                      get = { it.spoken },
                      set = AnnounceConfig::setSpoken,
                      help = "Lets Home Assistant and your own tools say a short message on this Portal. Never during " +
                          "quiet hours, Do Not Disturb, a call or a Jarvis conversation.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.SPOKEN_ANNOUNCEMENTS),
              ),
          defaults = { AnnounceConfig.Settings() },
          onApplied = { c, _ -> if (!AnnounceConfig.load(c).spoken) SpokenAnnouncements.stopIfAny() },
      )
}
