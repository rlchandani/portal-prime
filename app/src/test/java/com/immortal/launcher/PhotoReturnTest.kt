/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The household's own photos come back when they couldn't be read at the start, e.g. because Wi-Fi came up later. */
class PhotoReturnTest {
  private val minute = 60_000L
  private val hour = 60 * minute

  private fun waits(back: PhotoReturn, from: Long, count: Int): List<Long> {
    var now = from
    return (1..count).map { back.nextWaitMs(now).also { now += it } / minute }
  }

  @Test fun theStepsGrowAndTheNetworkStartsThemOver() {
    val back = PhotoReturn()
    back.standsIn(hour)
    assertEquals(listOf(1L, 2L, 5L, 15L, 15L), waits(back, hour, 5))
    back.networkReturned(2 * hour)
    assertEquals(listOf(1L, 2L, 5L, 15L), waits(back, 2 * hour, 4))
  }

  @Test fun afterADayOnceAnHourUntilTheNetworkReturns() {
    val back = PhotoReturn()
    back.standsIn(0)
    assertEquals(listOf(1L, 60L, 60L), waits(back, 24 * hour - 1, 3))
    back.networkReturned(30 * hour)
    assertEquals(1L, waits(back, 30 * hour, 1).single())
  }

  @Test fun photosThatAreListedButCannotBeShownDontStartOverEachTime() {
    val back = PhotoReturn()
    back.standsIn(0)
    waits(back, 0, 3)
    assertEquals(8 * minute, back.tookOver(8 * minute))
    back.standsIn(9 * minute)
    assertEquals("goes on", 15L, waits(back, 9 * minute, 1).single())
    back.tookOver(24 * minute)
    back.standsIn(5 * hour)
    assertEquals("they were fine for hours", 1L, waits(back, 5 * hour, 1).single())
  }

  @Test fun photosThatKeepCrashingTheSlideshowWaitLongerEachTime() {
    val back = PhotoReturn()
    var now = 0L
    val waits = (1..5).map {
      back.standsIn(now, crashed = true)
      assertFalse("the network was not what was missing", back.networkReturned(now))
      val wait = waits(back, now, 1).single()
      back.tookOver(now + wait * minute)
      now += wait * minute + 2 * hour // They ran for two hours each time.
      wait
    }
    assertEquals(listOf(1L, 2L, 5L, 15L, 15L), waits)
    back.standsIn(now + 24 * hour, crashed = true)
    assertEquals("a whole day without a crash", 1L, waits(back, now + 24 * hour, 1).single())
    back.tookOver(now + 25 * hour)
    back.standsIn(now + 26 * hour)
    assertTrue("an outage", back.networkReturned(now + 26 * hour))
  }

  @Test fun onlyAChosenSourceOfPhotosIsAskedAgain() {
    val sources = listOf(PhotoFrameSource.Folder("/p", false, false), PhotoFrameSource.SharedAlbum("https://a.test", false),
        PhotoFrameSource.Immich("https://i.test", "k", null, false, false), PhotoFrameSource.WebDav("https://d.test", "", "", false, false),
        PhotoFrameSource.Smb("nas", "s", "", "", "", false))
    for (source in sources) assertTrue(source.setupKey, PhotoReturn.isFor(source))
    for (source in listOf(PhotoFrameSource.DefaultFeed, PhotoFrameSource.WebPage("https://w.test"))) assertFalse(PhotoReturn.isFor(source))
  }

  @Test fun aFolderHasPhotosOnceOneIsThere() {
    val dir = Files.createTempDirectory("photo-return").toFile()
    fun asked(path: String): Boolean = PhotoSourceListing.hasPhotos(PhotoFrameSource.Folder(path, includeVideo = false, shuffle = false), 1, 1)
    try {
      File(dir, "notes.txt").writeText("x")
      assertFalse(asked(dir.path))
      File(dir, "a.jpg").writeText("x")
      assertTrue(asked(dir.path))
      assertFalse(asked(File(dir, "gone").path))
    } finally { dir.deleteRecursively() }
  }

  private val trip = RemoteAlbum.Album("Trip", listOf("https://cdn.test/1", "https://cdn.test/2"))

  /** A frame whose shared album can't be read at the start, so the built-in photos stand in. */
  private fun withoutAlbum(mode: String = ScreensaverConfig.MODE_SMART, block: (PhotoFrameGoldenRig) -> Unit) {
    val rig = PhotoFrameGoldenRig(mapOf("mode" to mode, "source" to ScreensaverConfig.SOURCE_URL,
        "album_url" to "https://share.test/album"), options = PhotoFrameGoldenRig.Options(interactivePreview = true))
    try {
      rig.create(); rig.buildQuietly(); rig.start()
      if (rig.loads.isNotEmpty()) rig.deliver() // Engine styles load no first photo.
      rig.runDiscovery(); rig.advance(0)
      assertFalse(showsAlbum(rig))
      block(rig)
    } finally { rig.close() }
  }

  private fun showsAlbum(rig: PhotoFrameGoldenRig): Boolean =
      rig.preparations.isNotEmpty() || rig.loads.any { it.asset.key.contains("cdn.test") }

  /** The question that is out is answered with [album]. */
  private fun PhotoFrameGoldenRig.answer(with: RemoteAlbum.Album?) { album = with; runDiscovery(); advance(0) }

  @Test fun theAlbumTakesOverWhenItCanBeReadAgain() {
    for (mode in listOf(ScreensaverConfig.MODE_SMART, ScreensaverConfig.MODE_CLASSIC, "polaroid")) withoutAlbum(mode) { rig ->
      rig.advance(minute)
      assertEquals("$mode asks after a minute", 2, rig.discoveries.size)
      rig.answer(null)
      rig.advance(minute)
      assertEquals(2, rig.discoveries.size)
      rig.advance(minute)
      assertEquals("then after two", 3, rig.discoveries.size)
      rig.answer(RemoteAlbum.Album("Trip", emptyList()))
      assertFalse("an empty album is no success", showsAlbum(rig))
      rig.advance(5 * minute)
      assertEquals("then after five", 4, rig.discoveries.size)
      rig.answer(trip)
      assertEquals("the usual start", 5, rig.discoveries.size)
      rig.answer(trip)
      if (mode != ScreensaverConfig.MODE_CLASSIC) assertTrue(mode, showsAlbum(rig))
      assertTrue("$mode: ${rig.out.filter { "log " in it }}", rig.out.any { it.contains("own photos are back after 480 s (album)") })
      NetworkReturns.note()
      rig.advance(minute)
      assertEquals("nobody asks any more", 5, rig.discoveries.size)
      assertTrue("no links in the log", rig.out.none { it.contains("log ") && it.contains(".test") })
    }
  }

  @Test fun aSlowStartOfTheFoundPhotosIsNotInterrupted() = withoutAlbum { rig ->
    rig.advance(minute)
    rig.answer(trip)
    assertEquals("the start is out", 3, rig.discoveries.size)
    NetworkReturns.note()
    rig.advance(5 * minute - 1)
    assertEquals("nothing cuts it off", 3, rig.discoveries.size)
    rig.advance(1)
    assertEquals("it hangs", 4, rig.discoveries.size)
    rig.answer(trip)
    assertEquals(5, rig.discoveries.size)
    NetworkReturns.note(); rig.advance(0)
    rig.answer(null)
    rig.advance(minute)
    assertEquals("a start that failed is asked about again soon", 6, rig.discoveries.size)
  }

  @Test fun aShareThatStartsTwiceKeepsOneConnection() {
    var up = false
    Mockito.mockConstruction(SmbSource::class.java) { smb, _ ->
      Mockito.`when`(smb.connect()).thenAnswer { up }
      Mockito.`when`(smb.listImages(Mockito.anyInt())).thenReturn(listOf("a.jpg", "b.jpg"))
      Mockito.`when`(smb.photoCacheKey(Mockito.anyString())).thenAnswer { it.getArgument<String>(0) }
    }.use { shares ->
      val rig = PhotoFrameGoldenRig(mapOf("mode" to ScreensaverConfig.MODE_SMART, "source" to ScreensaverConfig.SOURCE_SMB,
          "smb_host" to "nas.test", "smb_share" to "photos"))
      try {
        rig.create(); rig.buildQuietly(); rig.start(); rig.deliver()
        rig.drain("io"); rig.advance(0)
        up = true
        // The share answers, but its start hangs for longer than the next question waits.
        val started = listOf(minute, 5 * minute).map { wait ->
          rig.advance(wait)
          rig.runDiscovery(); rig.advance(0)
          shares.constructed().last()
        }
        rig.drain("io"); rig.advance(0)
        Mockito.verify(started[0], Mockito.timeout(5_000)).close() // On a thread of its own.
        Mockito.verify(started[1], Mockito.never()).close()
      } finally { rig.close() }
    }
  }

  @Test fun aReturningNetworkIsNotWaitedFor() = withoutAlbum { rig ->
    repeat(2) { rig.advance(2 * minute); rig.answer(null) }
    val before = rig.discoveries.size
    NetworkReturns.note()
    rig.advance(0)
    assertEquals(before + 1, rig.discoveries.size)
    rig.answer(null)
    rig.advance(minute)
    assertEquals("and the steps begin again", before + 2, rig.discoveries.size)
  }

  @Test fun aHeldPhotoStaysUntilTheViewerGoesOn() = withoutAlbum { rig ->
    rig.advance(minute)
    rig.viewerPause(true)
    rig.answer(trip)
    assertEquals("the good answer came during the pause", 2, rig.discoveries.size)
    rig.advance(10 * minute)
    assertEquals("not asked while paused", 2, rig.discoveries.size)
    rig.viewerPause(false)
    rig.advance(minute)
    assertEquals(3, rig.discoveries.size)
    rig.answer(trip); rig.answer(trip)
    assertTrue(showsAlbum(rig))
  }

  @Test fun nothingHappensAfterTheShowEnded() = withoutAlbum { rig ->
    rig.advance(minute)
    rig.stop()
    rig.answer(trip)
    NetworkReturns.note()
    rig.advance(hour)
    assertEquals(2, rig.discoveries.size)
    assertFalse(showsAlbum(rig))
  }

  @Test fun chosenBuiltInPhotosAreLeftAlone() {
    val rig = PhotoFrameGoldenRig(mapOf("mode" to ScreensaverConfig.MODE_SMART))
    try {
      rig.create(); rig.buildQuietly(); rig.start(); rig.deliver(); rig.advance(0)
      NetworkReturns.note()
      rig.advance(2 * hour)
      assertEquals(0, rig.discoveries.size)
    } finally { rig.close() }
  }
}
