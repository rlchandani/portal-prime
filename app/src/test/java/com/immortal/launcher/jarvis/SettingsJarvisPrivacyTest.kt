/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import com.immortal.launcher.settings.SettingsRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Jarvis is told about a setting leaves the house (it runs on Gemini), so secrets must never be in it. */
class SettingsJarvisPrivacyTest {
  @Test fun `a secret is only ever described as set or not set`() {
    assertEquals("set", SettingsJarvisContext.shown("hunter2", private = true))
    assertEquals("not set", SettingsJarvisContext.shown("", private = true))
    assertEquals("not set", SettingsJarvisContext.shown(null, private = true))
  }

  @Test fun `a link is never passed on, because a share or feed link works as a key`() {
    assertEquals("set", SettingsJarvisContext.shown("https://calendar.google.com/calendar/ical/x/private-abc/basic.ics", private = false))
    assertEquals("set", SettingsJarvisContext.shown(" webcal://p1.icloud.com/published/2/abc", private = false))
    assertEquals("set", SettingsJarvisContext.shown("smb://user:pw@nas/photos", private = false))
  }

  @Test fun `ordinary values are unchanged`() {
    assertEquals(true, SettingsJarvisContext.shown(true, private = false))
    assertEquals(30, SettingsJarvisContext.shown(30, private = false))
    assertEquals("Family Area", SettingsJarvisContext.shown("Family Area", private = false))
    assertNull(SettingsJarvisContext.shown(null, private = false))
  }

  @Test fun `every password, token and masked feed in the registry counts as private`() {
    val private = SettingsRegistry.domains.flatMap { d -> d.privateKeys().map { "${d.id}.$it" } }
    for (key in listOf("maPassword", "maApiToken", "password"))
      assertTrue("$key must be private: $private", private.any { it.endsWith(".$key") })
    assertTrue("a masked calendar link must be private: $private", private.any { it.endsWith(".url") })
    val named = Regex("(?i)password|passwd|token|secret|apikey")
    val open = SettingsRegistry.domains.flatMap { d -> d.stringKeys().filter { named.containsMatchIn(it) && it !in d.privateKeys() }.map { "${d.id}.$it" } }
    assertEquals("text settings that look secret but are not marked so", emptyList<String>(), open)
  }
}
