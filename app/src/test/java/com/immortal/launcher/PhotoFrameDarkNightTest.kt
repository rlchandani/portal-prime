/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The quiet clock of a dark room holds the frame's weather, calendar and photo list rounds until it is light. */
class PhotoFrameDarkNightTest {
  private val hour = 60 * 60_000L

  private fun frame(vararg settings: Pair<String, Any?>, block: (PhotoFrameGoldenRig) -> Unit) {
    val rig = PhotoFrameGoldenRig(mapOf("interval_sec" to 3600, "album_refresh_min" to 60, "dark_room_clock" to true,
        "calendar_url" to "https://calendar.test/home.ics"))
    try {
      rig.reconfigure(mapOf(*settings))
      rig.create(); rig.buildQuietly(); rig.start()
      block(rig)
    } finally { rig.close() }
  }

  /** Work handed to any worker, and photo source reads: every round of every loop ends in one of these. */
  private fun rounds(rig: PhotoFrameGoldenRig): Int = rig.workers.values.sumOf { it.queue.size } + rig.discoveries.size

  private fun roundsWithin(rig: PhotoFrameGoldenRig, ms: Long): Int {
    val before = rounds(rig)
    rig.advance(ms)
    return rounds(rig) - before
  }

  private fun assertHeldWhileDark(rig: PhotoFrameGoldenRig) {
    val lit = roundsWithin(rig, hour)
    assertTrue("weather and calendar twice, the photo list once; was $lit", lit >= 5)
    rig.room(dark = true)
    rig.advance(20_000)
    assertEquals("eight dark hours", 0, roundsWithin(rig, 8 * hour))
    rig.room(dark = false)
    rig.advance(20_000)
    assertTrue("they go on when it is light", roundsWithin(rig, hour) >= 4)
  }

  @Test fun aFolderAndTheWeatherAreNotReadInTheDark() {
    val folder = java.nio.file.Files.createTempDirectory("dark-night").toFile()
    try {
      java.io.File(folder, "a_3000x2000.jpg").writeText("x")
      frame("mode" to ScreensaverConfig.MODE_SMART, "source" to ScreensaverConfig.SOURCE_FOLDER,
          "folder_path" to folder.path) { rig ->
        rig.deliver(); rig.drain("io"); rig.advance(0); rig.deliver()
        assertHeldWhileDark(rig)
      }
    } finally { folder.deleteRecursively() }
  }

  @Test fun aSharedAlbumIsNotReadInTheDark() = frame("mode" to "polaroid", "source" to ScreensaverConfig.SOURCE_URL,
      "album_url" to "https://share.test/album") { rig ->
    rig.discover(RemoteAlbum.Album("Trip", listOf("https://cdn.test/1")))
    rig.advance(0)
    assertHeldWhileDark(rig)
  }
}
