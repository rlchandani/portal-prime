/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What is typed on these pages lives in memory only, so a password never reaches Android's saved state. A page that
 * Android built anew when the Mini is turned would lose it.
 */
class FormsKeptWhenTurnedTest {
  private val manifest = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }.resolve("AndroidManifest.xml").readText()

  /** What Android leaves to the page itself, or null when there is no such page. */
  private fun handled(activity: String): Set<String>? =
      Regex("""<activity\s[^>]*android:name="\.$activity"[^>]*>""").find(manifest)?.value?.let { tag ->
        Regex("""android:configChanges="([^"]*)"""").find(tag)?.groupValues?.get(1).orEmpty().split('|').toSet()
      }

  @Test fun turningTheMiniKeepsWhatWasTyped() {
    val turning = setOf("orientation", "screenSize", "screenLayout", "smallestScreenSize")
    val pages = listOf("GuestSettingsActivity", "NewsSettingsActivity", "StocksSettingsActivity", "CryptoSettingsActivity",
        "OptionsSettingsActivity", "TodoSettingsActivity", "WhosTherePersonActivity")
    for (page in pages) assertEquals("$page misses", emptySet<String>(), turning - handled(page).orEmpty())
  }
}
