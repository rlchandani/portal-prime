/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.CalendarWeekConfig
import com.immortal.launcher.FeatureRegistry

/** Settings › Widgets › Calendar › The coming week ([CalendarWeekConfig]). Home follows the saved value by itself. */
internal object CalendarWeekSettings {
  val domain: SettingsDomain<CalendarWeekConfig.Settings> =
      SettingsDomain(
          id = "calendarweek",
          title = "The coming week",
          load = CalendarWeekConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      FeatureRegistry.CALENDAR_WEEK.title,
                      get = { it.enabled },
                      set = CalendarWeekConfig::setEnabled,
                      help = "Tap the Calendar card on Home to see the events of the next 7 days, with their end time and " +
                          "place. Hidden while guests are here. Off, a tap does nothing.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.CALENDAR_WEEK),
              ),
          defaults = { CalendarWeekConfig.Settings() },
      )
}
