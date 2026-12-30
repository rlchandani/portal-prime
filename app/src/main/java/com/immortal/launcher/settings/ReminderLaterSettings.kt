/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.FeatureRegistry
import com.immortal.launcher.ReminderLaterConfig

/** Settings › Home Screen › Later buttons on a due reminder ([ReminderLaterConfig]). The banner follows the saved value by itself. */
internal object ReminderLaterSettings {
  val domain: SettingsDomain<ReminderLaterConfig.Settings> =
      SettingsDomain(
          id = "reminderlater",
          title = "Later buttons on a due reminder",
          load = ReminderLaterConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      FeatureRegistry.REMINDER_LATER.title,
                      get = { it.enabled },
                      set = ReminderLaterConfig::setEnabled,
                      help = "Adds \"In 10 min\" and \"In an hour\" to a reminder that is due on this Portal's Home. The new " +
                          "time counts everywhere: every Portal and the phone get it.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.REMINDER_LATER),
              ),
          defaults = { ReminderLaterConfig.Settings() },
      )
}
