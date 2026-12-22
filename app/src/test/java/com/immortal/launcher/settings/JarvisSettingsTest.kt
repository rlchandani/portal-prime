/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.jarvis.wake.JarvisWakeConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings › Jarvis: "Hey Jarvis on this Portal" is registered, off until someone turns it on, and has one home. */
class JarvisSettingsTest {
  @Suppress("UNCHECKED_CAST")
  private val spec = JarvisSettings.domain.specs.first { it.key == "wakeOnScreens" } as BoolSpec<JarvisWakeConfig.Settings>

  @Suppress("UNCHECKED_CAST")
  private val learn =
      JarvisSettings.domain.specs.first { it.key == "learnFromConversations" } as BoolSpec<JarvisWakeConfig.Settings>

  @Test fun learningFromConversationsDefaultsOffUntilTheOwnerTurnsItOn() {
    assertEquals(false, JarvisWakeConfig.Settings().learnFromConversations)
    assertEquals(false, learn.get(requireNotNull(JarvisSettings.domain.defaults)()))
    assertEquals("Jarvis learns from conversations", learn.title)
  }

  @Test fun whatJarvisKnowsIsANavRowToItsScreen() {
    val nav = JarvisSettings.domain.specs.first { it.key == JarvisSettings.KNOWS_KEY } as NavSpec<*>
    assertEquals(com.immortal.launcher.memory.JarvisKnowsActivity::class.java, nav.activity)
  }

  @Test fun teachJarvisYourVoiceIsANavRowToTheCaptureScreen() {
    val nav = JarvisSettings.domain.specs.first { it.key == JarvisSettings.TEACH_VOICE_KEY } as NavSpec<*>
    assertEquals(com.immortal.launcher.jarvis.wake.capture.WakeCaptureActivity::class.java, nav.activity)
  }

  @Test fun heyJarvisIsThisPortalsOwnSwitchAndDefaultsOff() {
    assertEquals(false, JarvisWakeConfig.Settings().wakeOnScreens)
    assertEquals(false, spec.get(requireNotNull(JarvisSettings.domain.defaults)()))
    assertEquals("Hey Jarvis on this Portal", spec.title)
    assertEquals(SettingScope.DEVICE, spec.scope)
    assertTrue("jarvis.wakeOnScreens" in SettingsSyncCatalog.NEVER_SYNC)
    assertEquals(setOf("wakeOnScreens"), JarvisSettings.domain.portalOnlyToTurnOn)
  }

  @Test fun wakeWordIsATwoOptionEnumDefaultingToHeyJarvis() {
    assertEquals("hey_jarvis", JarvisWakeConfig.Settings().wakeWord)
    @Suppress("UNCHECKED_CAST")
    val enum = JarvisSettings.domain.specs.first { it.key == "wakeWord" } as EnumSpec<JarvisWakeConfig.Settings>
    assertEquals("Wake word", enum.title)
    assertEquals(listOf("hey_jarvis" to "Hey Jarvis", "jarvis" to "Jarvis"), enum.options)
    assertEquals("hey_jarvis", enum.get(requireNotNull(JarvisSettings.domain.defaults)()))
  }

  @Test fun settingsCoverEveryPersistedField() {
    val fields = JarvisWakeConfig.Settings::class.java.declaredFields.map { it.name }.filterNot { it.contains('$') }.toSet()
    assertEquals(fields,
        JarvisSettings.domain.specs.map { it.key }.toSet() - JarvisSettings.KNOWS_KEY - JarvisSettings.TEACH_VOICE_KEY)
  }

  @Test fun registered() {
    assertTrue(SettingsDomains.all.any { it.id == JarvisSettings.domain.id })
  }

  @Test fun searchOpensSettingsJarvis() {
    assertEquals("jarvis", com.immortal.launcher.settingsControlHome("jarvis.wakeOnScreens"))
    assertEquals(com.immortal.launcher.SettingsGroup.CONNECTED_HOME, com.immortal.launcher.SettingsTree.page("jarvis")?.group)
  }
}
