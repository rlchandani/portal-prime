/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.ImmortalSettings
import org.junit.Assert.*
import org.junit.Test

class SettingsPresentationTest {
  @Test fun defaultsAreSimpleAndNewPreferencesAreRegistryBound() {
    val defaults = ImmortalSettings.Settings()
    assertFalse(defaults.advancedSettings)
    assertEquals("light", defaults.settingsTheme)
    assertTrue(SettingsDomains.immortal.specs.any { it.key == "advancedSettings" && it is BoolSpec })
    assertTrue(SettingsDomains.immortal.specs.any { it.key == "settingsTheme" && it is EnumSpec })
  }

  @Test fun technicalControlsAreClassifiedWithoutHidingEverydayPermissions() {
    assertTrue(SettingsPresentation.isAdvanced("screensaver", "cacheEnabled"))
    assertTrue(SettingsPresentation.isAdvanced("immortal", "maPassword"))
    assertTrue(SettingsPresentation.isAdvanced("immortal", "maApiToken"))
    assertTrue(SettingsPresentation.isAdvanced("immortal", "maPlayerId"))
    assertFalse(SettingsPresentation.isAdvanced("screensaver", "pauseAudioOnSleep"))
    assertFalse(SettingsPresentation.isAdvanced("immortal", "advancedSettings"))
  }

  @Test fun hidingAdvancedDoesNotChangeStoredConfiguration() {
    val configured = ImmortalSettings.Settings(
        advancedSettings = true, multiRoomEnabled = true, snapcastHost = "test.local",
        maUsername = "test", maPassword = "test-password",
        maApiToken = "test-api-token", maPlayerId = "snapcast:raw-player")
    val simple = configured.copy(advancedSettings = false)
    assertTrue(simple.multiRoomEnabled)
    assertEquals(configured.snapcastHost, simple.snapcastHost)
    assertEquals(configured.maUsername, simple.maUsername)
    assertEquals(configured.maPassword, simple.maPassword)
    assertEquals(configured.maApiToken, simple.maApiToken)
    assertEquals(configured.maPlayerId, simple.maPlayerId)
    assertEquals(SettingsDomains.immortal.flatJson(configured).get("maPassword"),
        SettingsDomains.immortal.flatJson(simple).get("maPassword"))
  }

  @Test fun jarvisLearningSaysWordsGoToACloudModelWithAdvancedOffToo() {
    val memory = com.immortal.launcher.SettingsPageSections.of("jarvis").single { it.header == "Memory" }
    assertTrue(memory.footer!!.contains("sent as text to a cloud AI model"))
    assertFalse(memory.footer!!.contains("on this Portal"))
    assertTrue(SettingsPresentation.conciseHelp("jarvis", "closerReading", "").contains("cloud AI model"))
    assertTrue(SettingsPresentation.conciseHelp("jarvis", "learnFromConversations", "").contains("Closer reading"))
    val closer = JarvisSettings.domain.specs.first { it.key == "closerReading" } as BoolSpec<*>
    assertTrue(closer.help!!.contains("cloud AI model"))
    assertTrue("the default is the owner's to change", com.immortal.launcher.jarvis.wake.JarvisWakeConfig.Settings().closerReading)
  }

  @Test fun callsDoorbellAndControlCenterExplainThemselvesWithoutAdvanced() {
    fun shown(domain: SettingsDomain<*>, key: String): String {
      val spec = domain.specs.single { it.key == key }
      val help = when (spec) {
        is BoolSpec<*> -> spec.help
        is EnumSpec<*> -> spec.help
        is IntSpec<*> -> spec.help
        else -> null
      }
      assertFalse("$key has nothing to say", help.isNullOrBlank())
      return SettingsPresentation.conciseHelp(domain.id, key, help).also { assertEquals(key, help, it) }
    }
    assertTrue(shown(DoorbellSettings.domain, "listen").contains("leave this on in at least one room"))
    listOf("chime", "cooldownSec").forEach { shown(DoorbellSettings.domain, it) }
    listOf("whoCanCall", "ringVolume", "quietMode", "dropInsOn", "messagesOn", "phonesOn")
        .forEach { shown(CallingSettings.domain, it) }
    listOf("portalMode", "bannersListen", "sharedRoom", "bannersInfo", "criticalSoundAtNight", "askUnlock", "askGarage",
        "mapPeople").forEach { shown(ControlCenterSettings.domain, it) }
    assertEquals("technical help stays in Advanced", "", SettingsPresentation.conciseHelp("doorbell", "trigger", "event.*"))
  }

  @Test fun everydayHelpUsesTheApprovedShortCopy() {
    assertEquals("Show photos when your Portal is idle.",
        SettingsPresentation.conciseHelp("screensaver", "enabled", "Technical explanation"))
    assertEquals("", SettingsPresentation.conciseHelp("immortal", "weatherUnit", "Technical explanation"))
  }
}
