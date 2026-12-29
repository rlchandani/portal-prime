/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.AlarmSkipConfig
import com.immortal.launcher.FeatureRegistry

/** Settings › Alarms & Wake › Skip the next ring ([AlarmSkipConfig]). */
internal object AlarmSkipSettings {
  val domain: SettingsDomain<AlarmSkipConfig.Settings> =
      SettingsDomain(
          id = "alarmskip",
          title = "Skip the next ring",
          load = AlarmSkipConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      FeatureRegistry.SKIP_NEXT_RING.title,
                      get = { it.enabled },
                      set = AlarmSkipConfig::setEnabled,
                      help = "Adds \"Skip next\" to repeating alarms in Tools › Alarm. The alarm stays quiet once, " +
                          "then rings as usual. Turning this off brings a skipped ring back.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.SKIP_NEXT_RING),
              ),
          defaults = { AlarmSkipConfig.Settings() },
          onApplied = { c, _ -> AlarmSkipConfig.settingsChanged(c) },
      )
}
