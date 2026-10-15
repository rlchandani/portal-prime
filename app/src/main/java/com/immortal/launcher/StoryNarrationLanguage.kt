/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.speech.tts.TextToSpeech
import java.util.Locale

/** The bundled stories are English; device language must not change their narration voice. */
internal fun configureStoryNarrationLanguage(setLanguage: (Locale) -> Int): String? =
    try {
      when (val result = setLanguage(Locale.ENGLISH)) {
        TextToSpeech.LANG_MISSING_DATA ->
            "English speech data is missing. You can still read the story."
        TextToSpeech.LANG_NOT_SUPPORTED ->
            "This speech engine doesn't support English. You can still read the story."
        else -> if (result >= TextToSpeech.LANG_AVAILABLE) null
            else "English narration couldn't be prepared. You can still read the story."
      }
    } catch (_: Exception) {
      "English narration couldn't be prepared. You can still read the story."
    }
