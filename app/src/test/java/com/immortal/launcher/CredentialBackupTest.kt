/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Android's own backup would keep passwords, tokens, keys, private addresses and voices unsealed, so they stay out of it. */
class CredentialBackupTest {
  @Test fun everyStoreWithACredentialStaysOutOfAndroidsBackup() {
    val expected = STORES.map { "sharedpref/$it.xml" } + OTHER_PLACES + VOICES + PHOTOS
    for ((rules, section) in listOf("backup_rules" to "full-backup-content", "data_extraction_rules" to "cloud-backup",
        "data_extraction_rules" to "device-transfer"))
      assertEquals("$rules, $section", expected.sorted(), excluded(rules, section).sorted())
  }

  @Test fun theManifestUsesTheseRules() {
    val manifest = File(main(), "AndroidManifest.xml").readText()
    assertTrue("android:fullBackupContent=\"@xml/backup_rules\"" in manifest)
    assertTrue("android:dataExtractionRules=\"@xml/data_extraction_rules\"" in manifest)
  }

  /** A renamed store would be in the backup again under its new name. */
  @Test fun everyListedStoreExistsUnderThisName() {
    val sources = sources().values
    for (store in STORES) assertTrue(store, sources.any { "\"$store\"" in it })
  }

  @Test fun theVoicesAndPhotosAreWhereTheRulesSay() {
    assertEquals("screensaver-media-cache", MediaCache.DIR)
    assertTrue(sources().values.any { "const val DIR = \"nogap\"" in it })
    assertEquals("wake", com.immortal.launcher.jarvis.wake.WakeModelStore.DIR)
    assertTrue(sources().values.any { "File(context.getExternalFilesDir(null) ?: context.filesDir, \"room-capture\")" in it })
    assertTrue(sources().values.any { "File(context.filesDir, \"leave_note.m4a\")" in it })
    assertTrue(sources().values.any { "const val DIR = \"wake-capture\"" in it })
  }

  /** Finds a new store by the names of what it saves; one that keeps its data as JSON must be added by hand. */
  @Test fun aNewStoreWithACredentialIsNoticed() {
    val found = sources().filterValues { CREDENTIAL.containsMatchIn(it) }.values
        .flatMap { source -> STORE_NAME.findAll(source).map { it.groupValues[1] } }.toSet()
    assertTrue("the check finds the known ones", found.containsAll(setOf("immortal_ha", "mqtt_publisher", "fleet_agent")))
    assertEquals("Exclude them in both rule files and add them to STORES", emptySet<String>(), found - STORES - NOT_SECRET)
  }

  private fun excluded(rules: String, section: String): List<String> {
    val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(main(), "res/xml/$rules.xml"))
    val sections = document.getElementsByTagName(section)
    assertEquals("$rules has one $section", 1, sections.length)
    val rows = (sections.item(0) as Element).getElementsByTagName("exclude")
    return (0 until rows.length).map { rows.item(it) as Element }.map { "${it.getAttribute("domain")}/${it.getAttribute("path")}" }
  }

  private fun sources(): Map<String, String> = File(main(), "java/com/immortal/launcher").walkTopDown()
      .filter { it.extension == "kt" }.associate { it.path to it.readText() }

  private fun main(): File = listOf(File("src/main"), File("app/src/main")).first { it.exists() }

  private companion object {
    /** Preference files with a password, token, key or private address, and the sync ledger that belongs to them. */
    val STORES = setOf(
        "fleet_agent", "fleet_backup_key", "hearthpane_control_center", "immortal_alpaca",
        "immortal_cameras", "immortal_guest", "immortal_ha", "immortal_household",
        "immortal_screensaver", "immortal_settings", "mqtt_publisher", "remote_pairing",
        "remote_presets", "remote_roster", "hearthpane_calling_data", "immortal_home_dashboard",
        "immortal_http_cache", "immortal_news", "immortal_weather", "immortal_settings_sync",
    )
    /** Photo addresses, states from Home Assistant, web sign-ins, the fleet token for the setup kit. */
    val OTHER_PLACES = setOf("file/face_focus.json", "file/control_center_last_known.json", "root/app_webview", "external/fleet")
    /** Voice profiles, personal wake words and recordings of the household; each may be in either place. */
    val VOICES = setOf("file/wake", "file/leave_note.m4a", "file/room-capture", "external/wake",
        "external/wake-capture", "external/room-capture", "external/nogap")
    /** Private photos, as the photo frame keeps them. */
    val PHOTOS = setOf("file/screensaver-media-cache")
    /** Looked at: a camera's name in Home Assistant, and what somebody is called. */
    val NOT_SECRET = setOf("immortal_doorbell", "immortal_welcome")
    val CREDENTIAL = Regex("putString(Set)?\\(\\s*\"?\\w*(pass|token|secret|pin_hash|_key|key_id|url|host|user|session|roster|camera)", RegexOption.IGNORE_CASE)
    val STORE_NAME = Regex("\\b\\w*PREFS = \"(\\w+)\"")
  }
}
