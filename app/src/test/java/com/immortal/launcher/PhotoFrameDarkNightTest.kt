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
  private val minute = 60_000L
  private val hour = 60 * minute
  private var weather = 0
  private var calendar = 0
  /** What the weather answers; "" is a failure. */
  private var sky = "sunny 21"

  private fun frame(vararg settings: Pair<String, Any?>, block: (PhotoFrameGoldenRig) -> Unit) {
    val rig = PhotoFrameGoldenRig(mapOf("interval_sec" to 3600, "album_refresh_min" to 60, "dark_room_clock" to true,
        "calendar_url" to "https://calendar.test/home.ics"))
    try {
      rig.reconfigure(mapOf(*settings))
      rig.weatherFeed { weather++; sky }
      rig.calendarFeed { calendar++; CalendarFeed.Result(emptyList()) }
      rig.create(); rig.buildQuietly(); rig.start()
      block(rig)
    } finally { rig.close() }
  }

  /** The weather and the calendar are read and answered now: only then do they set their next round. */
  private fun answer(rig: PhotoFrameGoldenRig) { rig.drain("meta"); rig.advance(0) }

  /** Photo list work: handed to a worker other than theirs, or a photo source read. */
  private fun lists(rig: PhotoFrameGoldenRig): Int =
      rig.workers.filterKeys { it != "meta" }.values.sumOf { it.queue.size } + rig.discoveries.size

  private data class Rounds(val weather: Int, val calendar: Int, val lists: Int)

  /** The rounds of the next [steps] times [stepMs], each read answered at the end of its step. */
  private fun roundsWithin(rig: PhotoFrameGoldenRig, steps: Int, stepMs: Long = minute): Rounds {
    val before = Rounds(weather, calendar, lists(rig))
    repeat(steps) { rig.advance(stepMs); answer(rig) }
    return Rounds(weather - before.weather, calendar - before.calendar, lists(rig) - before.lists)
  }

  private fun assertHeldWhileDark(rig: PhotoFrameGoldenRig) {
    answer(rig)
    assertEquals("the first weather", 1, weather)
    assertEquals("the first calendar", 1, calendar)
    val lit = roundsWithin(rig, 60)
    assertEquals("weather every half hour", 2, lit.weather)
    assertEquals("calendar every half hour", 2, lit.calendar)
    assertTrue("the photo list once; was $lit", lit.lists >= 1)
    rig.room(dark = true)
    rig.advance(20_000); answer(rig)
    assertEquals("eight dark hours", Rounds(0, 0, 0), roundsWithin(rig, 16, 30 * minute))
    rig.room(dark = false)
    rig.advance(20_000); answer(rig)
    val light = roundsWithin(rig, 65)
    assertTrue("they go on when it is light; was $light", light.weather >= 2 && light.calendar >= 2)
  }

  /** Weather reads beyond the first two, two lit minutes from now. */
  private fun weatherSoon(rig: PhotoFrameGoldenRig): Int { roundsWithin(rig, 2); return weather - 2 }

  @Test fun aReadAnsweredInTheDarkSetsNoNewRoundUntilItIsLight() {
    for (late in listOf("sunny 21", "")) {
      weather = 0; calendar = 0; sky = "sunny 21"
      frame("mode" to ScreensaverConfig.MODE_SMART) { rig ->
        rig.deliver()
        answer(rig)
        rig.advance(30 * minute) // Both are asked again, and the room turns dark before they answer.
        rig.room(dark = true)
        rig.advance(20_000)
        assertEquals(1 to 1, weather to calendar)
        sky = late
        answer(rig)
        assertEquals("answered in the dark", 2 to 2, weather to calendar)
        repeat(3) { NetworkReturns.note() }
        val dark = roundsWithin(rig, 16, 30 * minute)
        assertEquals("'$late'", 0 to 0, dark.weather to dark.calendar)
        rig.room(dark = false)
        rig.advance(20_000); answer(rig)
        assertTrue("'$late': an answer that old, or a failure, is asked again soon", weatherSoon(rig) >= 1)
      }
    }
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
