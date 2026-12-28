/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.OtaWaitConfig

/** Settings › About & Health › Automatic updates ([OtaWaitConfig]). */
internal object UpdateSettings {
  const val WAIT_DAYS = "waitDays"

  private fun label(days: Int): String = when (days) {
    OtaWaitConfig.NO_WAIT -> "No wait"
    1 -> "1 day"
    else -> "$days days"
  }

  val domain: SettingsDomain<OtaWaitConfig.Settings> =
      SettingsDomain(
          id = "updates",
          title = "Automatic updates",
          load = OtaWaitConfig::load,
          specs =
              listOf(
                  EnumSpec(
                      WAIT_DAYS,
                      "Wait before installing a new version",
                      get = { it.days.toString() },
                      set = OtaWaitConfig::setDays,
                      options = OtaWaitConfig.CHOICES.map { it.toString() to label(it) },
                      coerce = { v -> OtaWaitConfig.parse(v)?.toString() },
                      help = "Counts from when this Portal first sees the version, while it is on. Update now never waits.",
                      // One Portal goes first and another follows: the same wait everywhere would undo that.
                      scope = SettingScope.DEVICE),
              ),
          defaults = { OtaWaitConfig.Settings() },
      )
}
