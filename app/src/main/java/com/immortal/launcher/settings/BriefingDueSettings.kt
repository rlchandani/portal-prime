/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.BriefingDueConfig
import com.immortal.launcher.FeatureRegistry

/**
 * Settings › Alarms & Wake › Reminders and birthdays in the briefing ([BriefingDueConfig]). The page reads the
 * saved value each time it opens.
 */
internal object BriefingDueSettings {
  val domain: SettingsDomain<BriefingDueConfig.Settings> =
      SettingsDomain(
          id = "briefingdue",
          title = "Reminders and birthdays in the briefing",
          load = BriefingDueConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      FeatureRegistry.BRIEFING_DUE.title,
                      get = { it.enabled },
                      set = BriefingDueConfig::setEnabled,
                      help = "The household's Good morning page also shows Home reminders due today or overdue, and birthdays " +
                          "and other countdowns that are today or tomorrow. A person's reminders and private ones never " +
                          "show there. They are not read aloud.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.BRIEFING_DUE),
              ),
          defaults = { BriefingDueConfig.Settings() },
      )
}
