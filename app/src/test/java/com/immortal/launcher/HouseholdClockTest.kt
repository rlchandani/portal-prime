/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HouseholdClockTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private fun at(time: String) = ZonedDateTime.parse("2026-12-04T$time:00Z").toInstant().toEpochMilli() // Friday
  private fun time(at: String, use24: Boolean) = HouseholdClock.time(at(at), use24, utc, Locale.US)

  @Test fun timeInBothFormats() {
    assertEquals(listOf("12:00 AM", "7:05 AM", "12:30 PM", "7:05 PM"),
        listOf("00:00", "07:05", "12:30", "19:05").map { time(it, use24 = false) })
    assertEquals(listOf("00:00", "07:05", "12:30", "19:05"),
        listOf("00:00", "07:05", "12:30", "19:05").map { time(it, use24 = true) })
  }

  @Test fun theSettingWinsOverTheLanguagesOwnHabit() {
    assertEquals("19:05", HouseholdClock.time(at("19:05"), true, utc, Locale.US))
    assertTrue(HouseholdClock.time(at("19:05"), false, utc, Locale.GERMANY).startsWith("7:05"))
  }

  @Test fun dayAndTimeInBothFormats() {
    assertEquals("Fri 7:05 PM", HouseholdClock.dayAndTime(at("19:05"), false, utc, Locale.US))
    assertEquals("Fri 19:05", HouseholdClock.dayAndTime(at("19:05"), true, utc, Locale.US))
  }

  @Test fun theBigClockHasNoAmPmAndNoLeadingZero() {
    assertEquals("7:05", HouseholdClock.face(at("19:05"), false, utc, Locale.US))
    assertEquals("19:05", HouseholdClock.face(at("19:05"), true, utc, Locale.US))
    assertEquals("7:05", HouseholdClock.face(at("07:05"), true, utc, Locale.US))
  }

  /** Screens can't be run here, so their source must not go back to the device's own clock format. */
  @Test fun theseScreensNeverAskTheDeviceForItsClockFormat() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }
    val bad = FOLLOWERS.filter { OWN_CLOCK.containsMatchIn(File(root, it).readText()) }
    assertTrue("Use HouseholdClock with ImmortalSettings.use24HourClock in: $bad", bad.isEmpty())
  }

  /**
   * Android's own 12/24-hour setting counts only where the household chose Automatic, and [ImmortalSettings] decides
   * that. The Digital world clock hands it Android's setting itself, to follow it live.
   */
  @Test fun onlyTheHouseholdsSettingAsksAndroidForItsClock() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }
    val asking = root.walkTopDown().filter { it.extension == "kt" && DEVICE_CLOCK.containsMatchIn(withoutComments(it.readText())) }.map { it.name }.toSet()
    assertEquals(setOf("ImmortalSettings.kt", "DigitalWorldClockWidget.kt"), asking)
  }

  /** A comment may name what the code must not use; a web address or a file type in a text starts no comment. */
  @Test fun commentsAreNoCodeAndTextsAreNoComments() {
    val comments = "/** [DateFormat.is24HourFormat] */\nval a = 1 // getTimeInstance\n/* getTimeFormat\n */"
    assertFalse(DEVICE_CLOCK.containsMatchIn(withoutComments(comments)))
    for (use in listOf("DateUtils.formatDateTime(c, t, DateUtils.FORMAT_SHOW_TIME)", "DateTimeFormatter.ofLocalizedTime(SHORT)",
        "DateTimeFormatter.ofLocalizedDateTime(SHORT)", "DateFormat.getTimeInstance()", "DateFormat.getDateTimeInstance()"))
      for (before in listOf("", "open(\"https://a.example\"); ", "type(\"image/*\"); ", "quote('\"'); ", "say(\"\\\"//\"); ", "raw(\"\"\"//\"\"\"); "))
        assertTrue(before + use, DEVICE_CLOCK.containsMatchIn(withoutComments(before + use)))
  }

  private fun withoutComments(source: String): String =
      TEXT_OR_COMMENT.replace(source) { if (it.value.startsWith("/")) " " else it.value }

  private companion object {
    val DEVICE_CLOCK = Regex("get(Date)?TimeInstance|getTimeFormat|is24HourFormat|formatDateTime|ofLocalized(Date)?Time")
    /** Texts are matched too, so that what looks like a comment inside one stays. */
    val TEXT_OR_COMMENT = Regex("\"\"\"[\\s\\S]*?\"\"\"|\"[^\"\\\\\\n]*+(?:\\\\.[^\"\\\\\\n]*+)*+\"|'(?:\\\\.|[^'\\\\\\n])'|/\\*[\\s\\S]*?\\*/|//[^\\n]*")
    val OWN_CLOCK = Regex("""getTimeInstance|is24HourFormat|"[^"\n]*h:mm[^"\n]*"""")
    val FOLLOWERS = listOf("ApprovedToolsSummaries.kt", "ApprovedToolsDiscovery.kt", "CallMessageListScreen.kt", "CallMessagePlayScreen.kt",
        "CallScreensEnded.kt", "CallsScreens.kt", "CallsGrandmaHome.kt", "HouseholdListTime.kt", "IssPasses.kt", "HomeNotes.kt",
        "HouseholdListSyncStatus.kt", "IntercomAskActivity.kt", "ControlCenterChrome.kt", "FreshPhotos.kt",
        "WhosTherePersonalHome.kt", "GuestUi.kt", "CallDayLabel.kt", "CallsHomeWidget.kt")
  }
}
