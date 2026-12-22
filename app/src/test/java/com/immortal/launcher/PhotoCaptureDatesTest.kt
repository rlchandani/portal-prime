/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.exifinterface.media.ExifInterface
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** "Photo date": only the camera's own capture day, read once, and nothing when it isn't known. */
class PhotoCaptureDatesTest {
  private val today = LocalDate.of(2026, 12, 22)
  private fun day(text: String?) = PhotoCaptureDate.parse(text, today)

  @Test fun aCameraDateIsItsCalendarDay() {
    assertEquals(LocalDate.of(2019, 7, 4), day("2019:07:04 23:59:59"))
    assertEquals(LocalDate.of(2019, 7, 4), day(" 2019-07-04T00:10:00+09:00 "))
    assertEquals("a real New Year", LocalDate.of(2024, 1, 1), day("2024:01:01 00:03:10"))
    assertEquals(LocalDate.of(1980, 1, 2), day("1980:01:02 09:00:00"))
  }

  @Test fun anythingDoubtfulIsUnknown() {
    listOf(null, "", "    :  :     :  :  ", "0000:00:00 00:00:00", "2019:13:04 10:00:00", "2019:02:30 10:00:00",
        "2019:07:04", "yesterday", "1601:01:02 10:00:00").forEach { assertNull("'$it'", day(it)) }
    listOf(1970, 1980, 1990, 2000, 2001, 2005).forEach { year ->
      listOf("00:00:00", "00:12:41", "17:30:02").forEach { assertNull("a clock that was never set", day("$year:01:01 $it")) }
    }
    assertNull("midnight exactly, any year", day("2015:01:01 00:00:00"))
    assertNull("it hasn't happened yet", day("2026:12:24 09:00:00"))
    assertNotNull("tomorrow already, further east", day("2026:12:23 01:00:00"))
  }

  @Test fun onlyTheCaptureTagCounts() {
    val edited = exif(ExifInterface.TAG_DATETIME to "2021:05:05 10:00:00",
        ExifInterface.TAG_DATETIME_DIGITIZED to "2021:05:05 10:00:00")
    assertNull(PhotoCaptureDate.of(edited))
    assertEquals(LocalDate.of(1998, 8, 2), PhotoCaptureDate.of(exif(
        ExifInterface.TAG_DATETIME_ORIGINAL to "1998:08:02 10:00:00", ExifInterface.TAG_DATETIME to "2021:05:05 10:00:00")))
  }

  @Test fun theLocationIsNeverRead() {
    val photo = exif(ExifInterface.TAG_DATETIME_ORIGINAL to "2019:07:04 10:00:00")
    PhotoCaptureDates().read("a") { photo }
    Mockito.verify(photo).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
    Mockito.verifyNoMoreInteractions(photo)
  }

  @Test fun eachPhotoIsOpenedOnceEvenWhenItSaysNothing() {
    val dates = PhotoCaptureDates()
    var opened = 0
    repeat(3) { assertNull(dates.read("none") { opened++; exif() }) }
    assertEquals(1, opened)
    assertNull(dates.known("none")!!.day)
    assertNull("not read yet", dates.known("new"))
  }

  @Test fun aReadThatFailedIsTriedAgainButNotForEver() {
    val dates = PhotoCaptureDates()
    var opened = 0
    assertNull(dates.read("nas") { opened++; throw java.io.IOException("away") })
    assertNull("nothing is known yet", dates.known("nas"))
    val photo = exif(ExifInterface.TAG_DATETIME_ORIGINAL to "2019:07:04 10:00:00")
    assertEquals(LocalDate.of(2019, 7, 4), dates.read("nas") { opened++; photo })
    assertEquals(2, opened)
    repeat(6) { dates.read("gone") { opened++; null } }
    assertEquals(2 + PhotoCaptureDates.MAX_TRIES, opened)
    assertNull(dates.known("gone")!!.day)
  }

  @Test fun theMemoryIsBounded() {
    val dates = PhotoCaptureDates(limit = 2)
    listOf("a", "b", "c").forEach { dates.read(it) { exif() } }
    assertNull(dates.known("a"))
    assertNotNull(dates.known("c"))
  }

  @Test fun aPairShowsADateOnlyWhenBothShareIt() {
    val d = LocalDate.of(2020, 1, 2)
    assertEquals(d, PhotoCaptureDate.shared(listOf(d)))
    assertEquals(d, PhotoCaptureDate.shared(listOf(d, d)))
    assertNull(PhotoCaptureDate.shared(listOf(d, d.plusDays(1))))
    assertNull(PhotoCaptureDate.shared(listOf(d, null)))
    assertNull(PhotoCaptureDate.shared(listOf(null, d)))
    assertNull(PhotoCaptureDate.shared(emptyList()))
  }

  @Test fun theTextGrowsWithTheScreen() {
    assertEquals(16f, PhotoCaptureDate.textSp(800f), 0f)
    assertEquals(20.5f, PhotoCaptureDate.textSp(1137f), .05f)
    assertEquals(26f, PhotoCaptureDate.textSp(2160f), 0f)
  }

  @Test fun theCaptionLineFollowsItsOwnSetting() {
    assertEquals(CaptionLines.Lines(null, null, "July 4, 2019"),
        CaptionLines.resolve(false, null, null, null, null, capture = "July 4, 2019"))
    assertNull(CaptionLines.resolve(true, null, null, null, null, capture = null))
    assertEquals("the place keeps to the face's setting", CaptionLines.Lines(null, "Paris, France", "July 4, 2019"),
        CaptionLines.resolve(true, "Paris, France", null, null, null, capture = "July 4, 2019"))
  }

  @Test fun theYearsAgoBadgeStaysAboveTheDate() {
    val now = today.atTime(8, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    assertEquals("3 years ago today", PhotoCaptureDate.memory(today.minusYears(3), now))
    assertEquals("1 year ago today", PhotoCaptureDate.memory(today.minusYears(1), now))
    assertNull(PhotoCaptureDate.memory(today.minusYears(3).plusDays(1), now))
    assertNull(PhotoCaptureDate.memory(today, now))
    val both = CaptionLines.Lines("3 years ago today", null, "December 22, 2023")
    assertEquals(both, CaptionLines.resolve(true, null, null, "3 years ago today", null, capture = "December 22, 2023"))
    assertEquals("as without the date, the badge keeps to the face's setting", both.copy(badge = null),
        CaptionLines.resolve(false, null, null, "3 years ago today", null, capture = "December 22, 2023"))
  }

  @Test fun withoutRoomForBothTheBadgeWins() {
    val both = CaptionLines.Lines("3 years ago today", "Paris, France", "December 22, 2023")
    assertEquals(both, CaptionLines.fitted(both, 280f, 281f))
    assertEquals(both.copy(date = null), CaptionLines.fitted(both, 282f, 281f))
    assertEquals("alone, the date stays", both.copy(badge = null), CaptionLines.fitted(both.copy(badge = null), 282f, 281f))
  }

  @Test fun theDatesPlaceOnlyGrowsUntilItsNeighbourChanges() {
    val sticky = StickyArea()
    assertNull(sticky.hold(false, null))
    val short = StickyArea.Area(900, 700, 1000, 760)
    assertEquals(short, sticky.hold(false, short))
    assertEquals("the date is gone, its place isn't", short, sticky.hold(false, null))
    assertEquals(StickyArea.Area(850, 700, 1000, 760), sticky.hold(false, StickyArea.Area(850, 710, 1000, 760)))
    assertNull("the music card came or went", sticky.hold(true, null))
  }

  private fun exif(vararg tags: Pair<String, String>): ExifInterface = Mockito.mock(ExifInterface::class.java).also { e ->
    tags.forEach { (tag, value) -> Mockito.`when`(e.getAttribute(tag)).thenReturn(value) }
  }
}
