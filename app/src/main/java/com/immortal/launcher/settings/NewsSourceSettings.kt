/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.FeatureRegistry
import com.immortal.launcher.NewsSourceConfig

/** Settings › Widgets › News › Source and age under headlines ([NewsSourceConfig]). Home follows the saved value by itself. */
internal object NewsSourceSettings {
  val domain: SettingsDomain<NewsSourceConfig.Settings> =
      SettingsDomain(
          id = "newssource",
          title = "Source and age under headlines",
          load = NewsSourceConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      FeatureRegistry.NEWS_SOURCE.title,
                      get = { it.enabled },
                      set = NewsSourceConfig::setEnabled,
                      help = "Adds a small line under each headline on Home’s News card, such as “BBC · 2 h”. A " +
                          "headline without a date shows its source only. Fewer headlines fit at once; scroll for the rest.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.NEWS_SOURCE),
              ),
          defaults = { NewsSourceConfig.Settings() },
      )
}
