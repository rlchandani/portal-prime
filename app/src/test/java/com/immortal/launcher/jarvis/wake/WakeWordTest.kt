/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The pure mapping between the stored setting, the staged file stem, and a manifest's `wake_word`. */
class WakeWordTest {
  @Test fun heyJarvisIsTheReliableDefault() {
    assertEquals(WakeWord.HEY_JARVIS, WakeWord.DEFAULT)
    assertEquals("hey_jarvis", WakeWord.DEFAULT.setting)
  }

  @Test fun eachWordStagesItsOwnFileStem() {
    assertEquals("hey_jarvis", WakeWord.HEY_JARVIS.stem)
    assertEquals("jarvis", WakeWord.JARVIS.stem)
  }

  @Test fun fromSettingMapsStoredValuesAndFallsBackForUnknownOrNull() {
    assertEquals(WakeWord.JARVIS, WakeWord.fromSetting("jarvis"))
    assertEquals(WakeWord.HEY_JARVIS, WakeWord.fromSetting("hey_jarvis"))
    assertEquals(WakeWord.DEFAULT, WakeWord.fromSetting("nonsense"))
    assertEquals(WakeWord.DEFAULT, WakeWord.fromSetting(null))
  }

  @Test fun fromManifestWordMatchesTheWakeWordField() {
    assertEquals(WakeWord.JARVIS, WakeWord.fromManifestWord("jarvis"))
    assertEquals(WakeWord.HEY_JARVIS, WakeWord.fromManifestWord("hey jarvis"))
  }

  @Test fun fromManifestWordIsLenientOnCaseAndUnderscores() {
    assertEquals(WakeWord.HEY_JARVIS, WakeWord.fromManifestWord("Hey_Jarvis"))
    assertEquals(WakeWord.HEY_JARVIS, WakeWord.fromManifestWord("  HEY JARVIS  "))
    assertEquals(WakeWord.JARVIS, WakeWord.fromManifestWord("JARVIS"))
  }

  @Test fun fromManifestWordRejectsAnythingElse() {
    assertNull(WakeWord.fromManifestWord(null))
    assertNull(WakeWord.fromManifestWord(""))
    assertNull(WakeWord.fromManifestWord("computer"))
  }
}
