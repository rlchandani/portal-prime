/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context

/**
 * The household's "Hey Jarvis on Hearthpane screens" choice (household scope: synced to every Portal in the home).
 * On by default (quiet hours still silence it). Edited only through [com.immortal.launcher.settings.JarvisSettings.domain]: on-device
 * Settings › Jarvis and the phone remote.
 */
internal object JarvisWakeConfig {
  private const val PREFS = "hearthpane_jarvis_wake"
  private const val KEY_ON_SCREENS = "wake_on_screens"
  private const val KEY_LEARN = "learn_from_conversations"
  private const val KEY_CLOSER = "closer_reading"
  private const val KEY_ARBITRATE = "arbitrate_across_portals"
  private const val KEY_WAKE_WORD = "wake_word"
  private const val KEY_WAKE_SOUND = "wake_sound"

  /**
   * [learnFromConversations]: Jarvis personalization (docs/plans/jarvis-personalization.md), off until the owner
   * turns it on; [com.immortal.launcher.memory.JarvisMemory] reads it. [closerReading] is plan D3's own switch under
   * it: whether Jarvis may also send what the person said (their words only, as text) for a closer read. On by
   * default (the plan's recommendation), and it only matters while learning is on.
   *
   * [arbitrateAcrossPortals]: when several Portals in earshot hear "Jarvis" at once, only the one
   * that heard it clearest answers and the rest stay quiet (Echo Spatial Perception). On by
   * default; turn it off to let every Portal open Jarvis independently.
   *
   * [wakeWord]: which word wakes Jarvis ([WakeWord.setting]: "hey_jarvis" / "jarvis"). Defaults to the longer
   * "hey_jarvis" — the bundled model is trained for it and it misfires least out of the box. The detector loads the
   * personal model staged for the chosen word ([WakeWordModel.load]).
   */
  data class Settings(
      val wakeOnScreens: Boolean = true,
      val learnFromConversations: Boolean = false,
      val closerReading: Boolean = true,
      val arbitrateAcrossPortals: Boolean = true,
      val wakeWord: String = WakeWord.DEFAULT.setting,
      /** A short soft tone the instant "Hey Jarvis" is heard, before the card appears (~1 s later). On by default. */
      val wakeSound: Boolean = true,
  )

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = prefs(c).let { p ->
    Settings(wakeOnScreens = p.getBoolean(KEY_ON_SCREENS, true), learnFromConversations = p.getBoolean(KEY_LEARN, false),
        closerReading = p.getBoolean(KEY_CLOSER, true),
        arbitrateAcrossPortals = p.getBoolean(KEY_ARBITRATE, true),
        wakeWord = p.getString(KEY_WAKE_WORD, WakeWord.DEFAULT.setting) ?: WakeWord.DEFAULT.setting,
        wakeSound = p.getBoolean(KEY_WAKE_SOUND, true))
  }

  fun setWakeOnScreens(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ON_SCREENS, on).apply()

  /** Store the chosen wake word; an unknown value is normalised to the [WakeWord.DEFAULT] so the detector never stalls. */
  fun setWakeWord(c: Context, value: String) =
      prefs(c).edit().putString(KEY_WAKE_WORD, WakeWord.fromSetting(value).setting).apply()

  fun setWakeSound(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_WAKE_SOUND, on).apply()

  fun setArbitrateAcrossPortals(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ARBITRATE, on).apply()

  fun setLearnFromConversations(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_LEARN, on).apply()

  fun setCloserReading(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_CLOSER, on).apply()
}
