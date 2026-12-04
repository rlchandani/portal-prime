/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home UX #3 (mock h3-after): a new photo each hour, captioned with when it was taken. */
class HomePhotoMemoryTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val seattle = TimeZone.getTimeZone("America/Los_Angeles")
  private val kolkata = TimeZone.getTimeZone("Asia/Kolkata")
  // 2026-12-04 11:28:00 PST.
  private val now = 1_796_412_480_000L

  @Test fun everyMomentInAnHourAgreesAndTheNextHourSteps() {
    val hour = HomePhotoMemory.hourOf(now, seattle)
    val sameHourLater = now + 31 * 60_000L
    assertEquals(hour, HomePhotoMemory.hourOf(sameHourLater, seattle))
    assertEquals(hour + 1, HomePhotoMemory.hourOf(now + 33 * 60_000L, seattle))
    val size = 7
    val index = HomePhotoMemory.indexForHour(hour, size)
    assertEquals(index, HomePhotoMemory.indexForHour(HomePhotoMemory.hourOf(sameHourLater, seattle), size))
    assertEquals((index + 1) % size, HomePhotoMemory.indexForHour(hour + 1, size))
  }

  @Test fun theHourFollowsLocalWallClockIncludingHalfHourZones() {
    // 11:28 local in Kolkata (UTC+5:30) is 05:58 UTC; the local hour turns at 12:00 local.
    val local1128 = 1_796_363_880_000L
    val hour = HomePhotoMemory.hourOf(local1128, kolkata)
    assertEquals(hour, HomePhotoMemory.hourOf(local1128 + 31 * 60_000L, kolkata))
    assertEquals(hour + 1, HomePhotoMemory.hourOf(local1128 + 32 * 60_000L, kolkata))
    assertEquals(32 * 60_000L, HomePhotoMemory.millisToNextHour(local1128, kolkata))
  }

  @Test fun millisToNextHourIsNeverZero() {
    assertEquals(HomePhotoMemory.HOUR_MS, HomePhotoMemory.millisToNextHour(0L, utc))
    assertEquals(1L, HomePhotoMemory.millisToNextHour(HomePhotoMemory.HOUR_MS - 1, utc))
    assertEquals(32 * 60_000L, HomePhotoMemory.millisToNextHour(now, seattle))
  }

  @Test fun indexWrapsAndHandlesEmptyAndNegativeHours() {
    assertEquals(-1, HomePhotoMemory.indexForHour(5, 0))
    assertEquals(0, HomePhotoMemory.indexForHour(5, 1))
    assertEquals(2, HomePhotoMemory.indexForHour(5, 3))
    assertEquals(2, HomePhotoMemory.indexForHour(-1, 3))
  }

  @Test fun attemptsStartAtTheHoursPhotoAndWrap() {
    assertEquals(listOf(2, 3, 0, 1), HomePhotoMemory.attemptOrder(6, 4))
    assertEquals(listOf(0, 1), HomePhotoMemory.attemptOrder(0, 2))
    assertEquals(emptyList<Int>(), HomePhotoMemory.attemptOrder(3, 0))
  }

  @Test fun fiveDotsWithTheCurrentOneMarked() {
    assertEquals(HomePhotoMemory.Dots(5, 0), HomePhotoMemory.dots(0, 40))
    assertEquals(HomePhotoMemory.Dots(5, 2), HomePhotoMemory.dots(12, 40))
    assertEquals(HomePhotoMemory.Dots(3, 1), HomePhotoMemory.dots(1, 3))
    assertNull(HomePhotoMemory.dots(0, 1))
    assertNull(HomePhotoMemory.dots(-1, 4))
  }

  @Test fun dateLineReadsLikeTheMock() {
    // 2026-11-21 14:05 PST, a Saturday (the mock's "Saturday, November 22" format).
    val taken = 1_795_298_700_000L
    assertEquals("Saturday, November 21", HomePhotoMemory.dateLine(taken, now, seattle, Locale.US))
  }

  @Test fun anotherYearsPhotoKeepsItsYearAndUnknownDatesAreOmitted() {
    // 2019-07-04 12:00 PDT, a Thursday.
    assertEquals("Thursday, July 4, 2019", HomePhotoMemory.dateLine(1_562_266_800_000L, now, seattle, Locale.US))
    assertNull(HomePhotoMemory.dateLine(null, now, seattle, Locale.US))
    assertNull(HomePhotoMemory.dateLine(0L, now, seattle, Locale.US))
  }

  @Test fun sourceLineNamesTheAlbum() {
    assertEquals("Family album · a new photo every hour", HomePhotoMemory.sourceLine("Family album", 24))
    assertEquals("A new photo every hour", HomePhotoMemory.sourceLine("  ", 24))
    assertEquals("Family album", HomePhotoMemory.sourceLine("Family album", 1))
    assertNull(HomePhotoMemory.sourceLine(null, 1))
  }

  @Test fun sourceNameIsTheNameTheSettingsAlreadyKnow() {
    val immich = ScreensaverConfig.Settings(source = ScreensaverConfig.SOURCE_IMMICH, immichUrl = "https://i", immichKey = "k",
        immichAlbumName = "Family album")
    assertEquals("Family album", HomePhotoMemory.sourceName(immich))
    assertEquals("Immich", HomePhotoMemory.sourceName(immich.copy(immichAlbumName = null)))
    val folder = ScreensaverConfig.Settings(source = ScreensaverConfig.SOURCE_FOLDER, folderPath = "/sdcard/Pictures/Family album/")
    assertEquals("Family album", HomePhotoMemory.sourceName(folder))
    val smb = ScreensaverConfig.Settings(source = ScreensaverConfig.SOURCE_SMB, smbHost = "nas", smbShare = "photos", smbPath = "")
    assertEquals("photos", HomePhotoMemory.sourceName(smb))
    assertEquals("2024", HomePhotoMemory.sourceName(smb.copy(smbPath = "family/2024")))
    val dav = ScreensaverConfig.Settings(source = ScreensaverConfig.SOURCE_DAV, davUrl = "https://nas/dav/Family%20album/")
    assertEquals("Family album", HomePhotoMemory.sourceName(dav))
    assertEquals("WebDAV", HomePhotoMemory.sourceName(dav.copy(davUrl = "https://nas")))
    val url = ScreensaverConfig.Settings(source = ScreensaverConfig.SOURCE_URL, albumUrl = "https://photos.app.goo.gl/x")
    assertEquals("Trip", HomePhotoMemory.sourceName(url, albumTitle = "Trip"))
    assertEquals("Shared album", HomePhotoMemory.sourceName(url, albumTitle = null))
    assertEquals("Hearthpane photos", HomePhotoMemory.sourceName(ScreensaverConfig.Settings()))
  }

  @Test fun theWholeStorageIsNamedForThePortalNotItsZeroFolder() {
    assertTrue(HomePhotoMemory.isStorageRoot("/storage/emulated/0"))
    assertTrue(HomePhotoMemory.isStorageRoot("/sdcard/"))
    assertTrue(!HomePhotoMemory.isStorageRoot("/storage/emulated/0/Pictures/Immortal"))
    assertTrue(!HomePhotoMemory.isStorageRoot(null))
  }
}
