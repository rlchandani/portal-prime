/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.PrefsPortal
import com.immortal.launcher.ScreensaverConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Picking built-in photos or a shared album in one room leaves another room's own source alone. */
class PhotoFrameSharedSourceTest {
  private val spec = PhotoFrameSyncSettings.domain.specs.first { it.key == "sharedSource" }

  private fun after(source: String, incoming: String, album: String? = null): ScreensaverConfig.Settings {
    val portal = PrefsPortal()
    portal.prefs("immortal_screensaver").edit().putString("source", source).putString("album_url", album).apply()
    spec.applyFrom(portal.context, JSONObject().put("sharedSource", incoming))
    return ScreensaverConfig.load(portal.context)
  }

  @Test fun aPrivateSourceIsNeverReplaced() {
    listOf(ScreensaverConfig.SOURCE_FOLDER, ScreensaverConfig.SOURCE_IMMICH, ScreensaverConfig.SOURCE_SMB,
        ScreensaverConfig.SOURCE_DAV, ScreensaverConfig.SOURCE_WEBURL).forEach { mine ->
      assertEquals(mine, after(mine, "default").source)
      assertEquals(mine, after(mine, "url:https://photos.example/a").source)
    }
  }

  @Test fun roomsOnSharedPhotosStillFollow() {
    assertEquals("https://photos.example/a", after(ScreensaverConfig.SOURCE_DEFAULT, "url:https://photos.example/a").albumUrl)
    assertEquals(ScreensaverConfig.SOURCE_DEFAULT,
        after(ScreensaverConfig.SOURCE_URL, "default", album = "https://photos.example/a").source)
  }
}
