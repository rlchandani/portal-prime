/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.FeatureRegistry
import com.immortal.launcher.NoteOnHome
import com.immortal.launcher.NoteOnHomeConfig

/** Settings › Home Screen › Show the note from Tools on Home ([NoteOnHomeConfig]). */
internal object NoteOnHomeSettings {
  val domain: SettingsDomain<NoteOnHomeConfig.Settings> =
      SettingsDomain(
          id = "noteonhome",
          title = "Note on Home",
          load = NoteOnHomeConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      FeatureRegistry.NOTE_ON_HOME.title,
                      get = { it.enabled },
                      set = NoteOnHomeConfig::setEnabled,
                      help = "From the next \"Save note\" in Tools › Leave a note, the text also shows on this Portal's Home. " +
                          "It leaves Home at 4:00 AM, unless \"Clear notes overnight\" is off, and stays in Tools. " +
                          "Hidden while guests are here.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.NOTE_ON_HOME),
              ),
          defaults = { NoteOnHomeConfig.Settings() },
          onApplied = { c, _ -> NoteOnHome.settingsChanged(c) },
      )
}
