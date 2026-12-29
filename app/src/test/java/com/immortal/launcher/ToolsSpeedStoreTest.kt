/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.nio.file.Files
import java.util.Calendar
import java.util.TimeZone
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The last finished speed test, kept through a restart: numbers and a time, nothing else. */
class ToolsSpeedStoreTest {
  private val zone = TimeZone.getTimeZone("America/Los_Angeles")
  private val directory = Files.createTempDirectory("speed-store").toFile()
  private val file = File(directory, "last.json")
  private val warnings = mutableListOf<String>()
  private val values = SpeedTestValues(12.4, 1.5, 212.4, 17.6)
  private val noon = at(2026, Calendar.DECEMBER, 29, 12)
  private val good = SavedSpeedTest(values, noon)

  @After fun cleanUp() { directory.deleteRecursively() }

  private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance(zone).apply {
    clear(); set(year, month, day, hour, minute, 0)
  }.timeInMillis

  /** A new repository is a restarted app: it knows only what is in the file. */
  private fun restarted(writer: (Runnable) -> Unit = { it.run() }) =
      ToolsSpeedRepository({ file }, { writer(it) }, { warnings += it })

  @Test fun aResultAndItsTimeSurviveARestart() {
    restarted().record(good)
    assertEquals(good, restarted().current())
    assertEquals(listOf("last.json"), directory.list()!!.toList())
    assertTrue(warnings.isEmpty())
  }

  @Test fun onlyNumbersAndTheTimeAreWritten() {
    restarted().record(good)
    val json = JSONObject(file.readText())
    assertEquals(setOf("v", "at", "pingMs", "jitterMs", "downMbps", "upMbps"), json.keys().asSequence().toSet())
    assertTrue(json.keys().asSequence().all { json.get(it) is Number })
  }

  @Test fun noFileIsNoResultAndNoWarning() {
    assertNull(restarted().current())
    assertTrue(warnings.isEmpty())
  }

  @Test fun aDamagedOrPartialFileIsNoResultAndTheNextTestRepairsIt() {
    val whole = SavedSpeedTestCodec.encode(good)
    val damaged = listOf("", " ", "{", "[]", "null", "\u0000\u0000", whole.dropLast(8), "x".repeat(10_000)) +
        listOf("v", "at", "pingMs", "jitterMs", "downMbps", "upMbps").map { JSONObject(whole).apply { remove(it) }.toString() }
    for (text in damaged) {
      warnings.clear()
      file.writeText(text)
      assertNull(text.take(40), restarted().current())
      assertEquals(text.take(40), 1, warnings.size)
      restarted().record(good)
      assertEquals(good, restarted().current())
    }
  }

  @Test fun impossibleNumbersAreNoResult() {
    val whole = SavedSpeedTestCodec.encode(good)
    for ((key, value) in listOf("downMbps" to 0, "upMbps" to -1, "pingMs" to 0, "jitterMs" to -1, "at" to 0,
        "at" to Long.MAX_VALUE, "v" to 2, "downMbps" to "fast")) {
      assertNull("$key=$value", SavedSpeedTestCodec.decode(JSONObject(whole).put(key, value).toString()))
    }
  }

  @Test fun aFileThatCannotBeReadIsNoResult() {
    assertTrue(file.mkdir())
    assertNull(restarted().current())
    assertEquals(1, warnings.size)
  }

  @Test fun aFailedWriteKeepsTheOldFileAndSaysSo() {
    restarted().record(good)
    // A folder in the temporary file's place makes the write fail before the swap.
    assertTrue(File(directory, "last.json.tmp/block").mkdirs())
    val app = restarted()
    val next = SavedSpeedTest(values.copy(downMbps = 90.0), noon + 1)
    app.record(next)
    assertEquals("this run still shows it", next, app.current())
    assertEquals(good, restarted().current())
    assertEquals(1, warnings.size)
  }

  @Test fun onlyACompleteTestIsKept() {
    assertEquals(good, SavedSpeedTest.ofFinished(values, 0, noon))
    assertNull(SavedSpeedTest.ofFinished(values, SpeedTestPresentation.UPLOAD, noon))
    assertNull(SavedSpeedTest.ofFinished(values.copy(upMbps = 0.0), 0, noon))
    assertNull(SavedSpeedTest.ofFinished(values.copy(downMbps = Double.POSITIVE_INFINITY), 0, noon))
    assertNull(SavedSpeedTest.ofFinished(values.copy(pingMs = Double.NaN), 0, noon))
  }

  @Test fun recordingAndPeekingNeverTouchTheFileOnTheCallersThread() {
    val queued = mutableListOf<Runnable>()
    var opened = 0
    val app = ToolsSpeedRepository({ opened++; file }, { queued += it }, { warnings += it })
    assertNull(app.peek())
    app.record(good)
    assertEquals(good, app.peek())
    assertEquals(0, opened)
    assertFalse(file.exists())
    queued.forEach { it.run() }
    assertEquals(good, restarted().current())
  }

  @Test fun aSlowFirstReadNeverReplacesANewerResult() {
    restarted().record(good)
    val newer = SavedSpeedTest(values.copy(downMbps = 90.0), noon + 1)
    lateinit var app: ToolsSpeedRepository
    var first = true
    app = ToolsSpeedRepository({
      if (first) { first = false; app.record(newer) }
      file
    }, { }, { warnings += it })
    assertEquals(newer, app.current())
    assertEquals(newer, app.peek())
  }

  @Test fun theDayIsNamedInTheHouseStyle() {
    fun day(savedAt: Long, now: Long = noon) = SpeedTestDay.of(savedAt, now, zone)
    assertEquals(SpeedTestDay.Today, day(at(2026, Calendar.DECEMBER, 29, 1)))
    assertEquals(SpeedTestDay.Yesterday, day(at(2026, Calendar.DECEMBER, 28, 23)))
    assertEquals(SpeedTestDay.On("Dec 22"), day(at(2026, Calendar.DECEMBER, 22, 9)))
    val newYear = at(2027, Calendar.JANUARY, 1, 9)
    assertEquals(SpeedTestDay.Yesterday, day(at(2026, Calendar.DECEMBER, 31, 22), newYear))
    assertEquals(SpeedTestDay.On("Dec 22, 2026"), day(at(2026, Calendar.DECEMBER, 22, 9), newYear))
  }

  @Test fun theDayChangesExactlyAtMidnight() {
    val midnight = at(2026, Calendar.DECEMBER, 29, 0)
    assertEquals(SpeedTestDay.Today, SpeedTestDay.of(midnight - 2, midnight - 1, zone))
    assertEquals(SpeedTestDay.Yesterday, SpeedTestDay.of(midnight - 1, midnight, zone))
    assertEquals(SpeedTestDay.Today, SpeedTestDay.of(midnight, midnight, zone))
  }

  @Test fun daylightSavingDaysAreWholeDays() {
    // 1 November 2026 lasts 25 hours, 8 March 2026 lasts 23.
    val longDay = at(2026, Calendar.NOVEMBER, 1, 0, 10)
    assertEquals(SpeedTestDay.Today, SpeedTestDay.of(longDay, at(2026, Calendar.NOVEMBER, 1, 23, 50), zone))
    assertEquals(SpeedTestDay.Yesterday, SpeedTestDay.of(longDay, at(2026, Calendar.NOVEMBER, 2, 0), zone))
    val beforeShortDay = at(2026, Calendar.MARCH, 7, 23, 50)
    assertEquals(SpeedTestDay.Yesterday, SpeedTestDay.of(beforeShortDay, at(2026, Calendar.MARCH, 8, 23, 50), zone))
    assertEquals(SpeedTestDay.On("Mar 7"), SpeedTestDay.of(beforeShortDay, at(2026, Calendar.MARCH, 9, 0), zone))
  }

  @Test fun aChangedTimeZoneNamesTheDayWhereThePortalIsNow() {
    val late = at(2026, Calendar.DECEMBER, 29, 22)
    val newYork = TimeZone.getTimeZone("America/New_York")
    assertEquals(SpeedTestDay.Today, SpeedTestDay.of(noon, late, zone))
    assertEquals(SpeedTestDay.Yesterday, SpeedTestDay.of(noon, late, newYork))
    // The library reads its cards again when either the day or the zone is different.
    assertEquals(WallClockDay.of(noon, zone), WallClockDay.of(late, zone))
    assertFalse(WallClockDay.of(noon, zone) == WallClockDay.of(noon, newYork))
  }

  @Test fun aTestFinishedOnThePageGetsADayOnlyWhenThatIsKnownAndPast() {
    assertNull(SpeedTestPresentation.finishedCaption(SpeedTestDay.Today))
    assertNull(SpeedTestPresentation.finishedCaption(SpeedTestDay.Unknown))
    assertEquals("From the last test, yesterday.", SpeedTestPresentation.finishedCaption(SpeedTestDay.Yesterday))
    assertEquals("From the last test, Dec 22.", SpeedTestPresentation.finishedCaption(SpeedTestDay.On("Dec 22")))
  }

  @Test fun aWrongClockNeverInventsADate() {
    assertEquals(SpeedTestDay.Unknown, SpeedTestDay.of(at(2026, Calendar.DECEMBER, 30, 1), noon, zone))
    assertEquals(SpeedTestDay.Unknown, SpeedTestDay.of(at(2019, Calendar.JANUARY, 1, 1), noon, zone))
    // A clock put right by a few minutes is still the same day.
    assertEquals(SpeedTestDay.Today, SpeedTestDay.of(noon + 300_000, noon, zone))
    // The file is kept, so the date returns once the clock is right.
    restarted().record(good)
    assertNotNull(restarted().current())
  }

  @Test fun theResultPanelSaysWhichDayItIsFrom() {
    assertEquals("From the last test, today.", SpeedTestPresentation.keptCaption(SpeedTestDay.Today))
    assertEquals("From the last test, yesterday.", SpeedTestPresentation.keptCaption(SpeedTestDay.Yesterday))
    assertEquals("From the last test, Dec 22.", SpeedTestPresentation.keptCaption(SpeedTestDay.On("Dec 22")))
    assertEquals("From an earlier test. Its date isn’t known.", SpeedTestPresentation.keptCaption(SpeedTestDay.Unknown))
  }
}
