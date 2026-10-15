/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.speech.tts.TextToSpeech
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoryNarrationLanguageTest {
  @Test fun frenchDefaultSucceedsWithEnglishOnlyEngineCalledOnce() {
    withDefaultLocale(Locale.FRANCE) {
      val requests = mutableListOf<Locale>()

      val error = configureStoryNarrationLanguage { locale ->
        requests += locale
        if (locale == Locale.ENGLISH) TextToSpeech.LANG_AVAILABLE
        else TextToSpeech.LANG_NOT_SUPPORTED
      }

      assertNull(error)
      assertEquals(listOf(Locale.ENGLISH), requests)
    }
  }

  @Test fun nonEnglishDefaultsRemainUnmodifiedAndEachRequestsEnglishOnce() {
    listOf(
        Locale.FRANCE,
        Locale.GERMANY,
        Locale.JAPAN,
        Locale.SIMPLIFIED_CHINESE,
        Locale("es", "ES"),
        Locale("ar", "EG"),
        Locale("tr", "TR"),
    ).forEach { defaultLocale ->
      withDefaultLocale(defaultLocale) {
        val requests = mutableListOf<Locale>()

        val error = configureStoryNarrationLanguage { locale ->
          requests += locale
          assertEquals(defaultLocale, Locale.getDefault())
          assertEquals(defaultLocale, Locale.getDefault(Locale.Category.DISPLAY))
          assertEquals(defaultLocale, Locale.getDefault(Locale.Category.FORMAT))
          TextToSpeech.LANG_AVAILABLE
        }

        assertNull(defaultLocale.toLanguageTag(), error)
        assertEquals(defaultLocale.toLanguageTag(), listOf(Locale.ENGLISH), requests)
        assertEquals(defaultLocale, Locale.getDefault())
        assertEquals(defaultLocale, Locale.getDefault(Locale.Category.DISPLAY))
        assertEquals(defaultLocale, Locale.getDefault(Locale.Category.FORMAT))
      }
    }
  }

  @Test fun allThreeAvailableStatusesReturnNoError() {
    listOf(
        TextToSpeech.LANG_AVAILABLE,
        TextToSpeech.LANG_COUNTRY_AVAILABLE,
        TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE,
    ).forEach { status ->
      val requests = mutableListOf<Locale>()

      val error = configureStoryNarrationLanguage { locale ->
        requests += locale
        status
      }

      assertNull("Availability status $status", error)
      assertEquals(listOf(Locale.ENGLISH), requests)
    }
  }

  @Test fun missingEnglishDataReturnsReadableStoryFallbackMessage() {
    val error = configureStoryNarrationLanguage { locale ->
      assertEquals(Locale.ENGLISH, locale)
      TextToSpeech.LANG_MISSING_DATA
    }

    assertEquals(
        "English speech data is missing. You can still read the story.",
        error,
    )
  }

  @Test fun unsupportedEnglishReturnsReadableStoryFallbackMessage() {
    val error = configureStoryNarrationLanguage { locale ->
      assertEquals(Locale.ENGLISH, locale)
      TextToSpeech.LANG_NOT_SUPPORTED
    }

    assertEquals(
        "This speech engine doesn't support English. You can still read the story.",
        error,
    )
  }

  @Test fun unknownNegativeStatusesReturnSafePreparationError() {
    listOf(-3, -42, Int.MIN_VALUE).forEach { status ->
      val error = configureStoryNarrationLanguage { locale ->
        assertEquals(Locale.ENGLISH, locale)
        status
      }

      assertEquals(
          "Unexpected status $status",
          "English narration couldn't be prepared. You can still read the story.",
          error,
      )
    }
  }

  @Test fun callbackExceptionReturnsSafeErrorWithoutExposingEngineDetails() {
    val requests = mutableListOf<Locale>()

    val error = configureStoryNarrationLanguage { locale ->
      requests += locale
      throw Exception("Private engine details: /data/vendor/tts/secret-voice")
    }

    assertEquals(
        "English narration couldn't be prepared. You can still read the story.",
        error,
    )
    assertEquals(listOf(Locale.ENGLISH), requests)
  }

  private fun withDefaultLocale(locale: Locale, block: () -> Unit) {
    val originalDefault = Locale.getDefault()
    val originalDisplay = Locale.getDefault(Locale.Category.DISPLAY)
    val originalFormat = Locale.getDefault(Locale.Category.FORMAT)
    try {
      Locale.setDefault(locale)
      block()
    } finally {
      Locale.setDefault(originalDefault)
      Locale.setDefault(Locale.Category.DISPLAY, originalDisplay)
      Locale.setDefault(Locale.Category.FORMAT, originalFormat)
    }
  }
}
