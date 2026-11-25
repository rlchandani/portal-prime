/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context

/**
 * The wake word the owner chose on this household: shorter "Jarvis", or the longer, more reliable "Hey Jarvis".
 * One value folds together the three forms the code needs — the stored setting value ([setting]), the stem of the
 * staged personal model's file pair (`wake/<stem>.{tflite,json}`, see [WakeModelStore]), and the way the word reads
 * to a person ([label]) in the "listening" indicator and the "heard you" log — plus the way a trained model's
 * manifest names it ([manifestWord], matched by [fromManifestWord]).
 *
 * "Hey Jarvis" is the default ([DEFAULT]): the bundled model is trained for it and it misfires least out of the box.
 * Pure; the only I/O is [current], which reads the household setting.
 */
internal enum class WakeWord(
    val setting: String,
    val stem: String,
    val label: String,
    val manifestWord: String,
) {
  HEY_JARVIS(setting = "hey_jarvis", stem = "hey_jarvis", label = "Hey Jarvis", manifestWord = "hey jarvis"),
  JARVIS(setting = "jarvis", stem = "jarvis", label = "Jarvis", manifestWord = "jarvis");

  companion object {
    /** Out of the box: the bundled model is "Hey Jarvis" and it is the more reliable of the two. */
    val DEFAULT = HEY_JARVIS

    /** The chosen word for a stored [setting] value, falling back to [DEFAULT] for a missing or unknown value. */
    fun fromSetting(setting: String?): WakeWord = entries.firstOrNull { it.setting == setting } ?: DEFAULT

    /**
     * The word a personal model's manifest `wake_word` field names ("jarvis" / "hey jarvis"), or null when it names
     * neither. Lenient on case and on a space vs an underscore, so "Hey_Jarvis" and "HEY JARVIS" both match.
     */
    fun fromManifestWord(word: String?): WakeWord? {
      val normalized = word?.trim()?.lowercase()?.replace('_', ' ') ?: return null
      return entries.firstOrNull { it.manifestWord == normalized }
    }

    /** The household's chosen word (reads [JarvisWakeConfig]). */
    fun current(context: Context): WakeWord = fromSetting(JarvisWakeConfig.load(context).wakeWord)
  }
}
