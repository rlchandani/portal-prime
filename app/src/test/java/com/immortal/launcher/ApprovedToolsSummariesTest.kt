/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

/** Real Config readers and JSON parsers run; only Android preference storage is replaced. */
class ApprovedToolsSummariesTest {
  private var previousLocale = Locale.getDefault()
  private var previousZone = java.util.TimeZone.getDefault()

  @Before fun useStableLocaleAndZone() {
    previousLocale = Locale.getDefault()
    previousZone = java.util.TimeZone.getDefault()
    Locale.setDefault(Locale.US)
    // Countdown days are calendar days, so NOW must be 1 Jan 1970 wherever the suite runs.
    java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
  }

  @After fun restoreLocaleAndZone() {
    Locale.setDefault(previousLocale)
    java.util.TimeZone.setDefault(previousZone)
  }

  @Test fun missingPreferencesReturnAllFiveEmptySummaries() {
    assertEquals(
        mapOf(
            "alarm" to "Off",
            "timers" to "Ready when you are",
            "countdowns" to "Add a date",
            "camera" to "No cameras yet",
            "notes" to "Nothing waiting",
        ),
        load(Fixture()),
    )
  }

  @Test fun populatedPreferencesRespectDeadlinesPluralityAlarmDaysAndBlankNotes() {
    val cases = listOf(
        HealthyCase("populated", {}, POPULATED_SUMMARIES),
        HealthyCase("repeating alarm", {
          `when`(it.alarm.getStringSet("days", null)).thenReturn(setOf("2", "6", "invalid"))
        }, POPULATED_SUMMARIES + ("alarm" to "07:05 · Repeating")),
        HealthyCase("unparseable repeat days", {
          `when`(it.alarm.getStringSet("days", null)).thenReturn(setOf("invalid"))
        }, POPULATED_SUMMARIES),
        HealthyCase("disabled saved alarm", {
          `when`(it.alarm.getBoolean("enabled", false)).thenReturn(false)
        }, POPULATED_SUMMARIES + ("alarm" to "Off")),
        HealthyCase("two future timers", {
          `when`(it.timers.getString("timers", null)).thenReturn(TWO_RUNNING_TIMERS)
        }, POPULATED_SUMMARIES + ("timers" to ToolsSummaryText.timers(2, 1001L, paused = 0, use24 = true))),
        HealthyCase("past and exactly due timers", {
          `when`(it.timers.getString("timers", null)).thenReturn(NO_RUNNING_TIMERS)
        }, POPULATED_SUMMARIES + ("timers" to "Ready when you are")),
        HealthyCase("paused household timer", {
          val paused = requireNotNull(SharedTimerOps.create("0123456789ab", "Tea", "Kitchen", "p1", 60_000L, NOW, "p1")
              ?.let { t -> SharedTimerOps.pause(t, NOW, "p1") })
          val saved = ScreensaverTestPrefs(mapOf("timers" to SharedTimerWire.encodeStore(listOf(paused))))
          `when`(it.timers.getString("timers", null)).thenReturn(NO_RUNNING_TIMERS)
          `when`(it.context.getSharedPreferences("immortal_shared_timers", Context.MODE_PRIVATE)).thenReturn(saved)
        }, POPULATED_SUMMARIES + ("timers" to "1 paused")),
        HealthyCase("whitespace note", {
          `when`(it.notes.getString("text_note", "")).thenReturn(" \t\n ")
        }, POPULATED_SUMMARIES + ("notes" to "Nothing waiting")),
        HealthyCase("null note", {
          `when`(it.notes.getString("text_note", "")).thenReturn(null)
        }, POPULATED_SUMMARIES + ("notes" to "Nothing waiting")),
    )
    cases.forEach { case ->
      val fixture = Fixture(populated = true)
      case.configure(fixture)
      assertEquals(case.name, case.expected, load(fixture))
    }
  }

  @Test fun theLampCardShowsHowTheLampWasLeft() {
    val cases = listOf(
        emptyMap<String, Any?>() to "90% · warm",
        mapOf("brightness" to .35f, "warmth" to .2f, "red" to false) to "35% · cool",
        mapOf("brightness" to .35f, "warmth" to .2f, "red" to true) to "Red night light",
        mapOf("brightness" to 7f, "warmth" to "x") to "90% · warm",
    )
    cases.forEach { (saved, expected) ->
      val fixture = Fixture()
      val lamp = ScreensaverTestPrefs(saved) // built first: it stubs a mock of its own
      `when`(fixture.context.getSharedPreferences(LampStore.PREFS, Context.MODE_PRIVATE)).thenReturn(lamp)
      val card = org.mockito.Mockito.mockStatic(android.text.format.DateFormat::class.java).use {
        ApprovedToolsSummaries.load(fixture.context, nowMillis = NOW)["lamp"]
      }
      assertEquals("saved=$saved", expected, card)
      assertEquals("reading never writes", 0, lamp.writeCount)
    }
  }

  @Test fun wrongTypedCountdownEventsMakeOnlyCountdownsUnavailable() {
    val fixture = Fixture(populated = true)
    doThrow(ClassCastException("events contains an integer"))
        .`when`(fixture.countdowns).getString("events", null)

    assertEquals(POPULATED_SUMMARIES + ("countdowns" to "Unavailable"), load(fixture))
  }

  @Test fun wrongTypedAlarmDaysDoNotPreventOtherFeaturesFromLoading() {
    val fixture = Fixture(populated = true)
    doThrow(ClassCastException("days contains a string"))
        .`when`(fixture.alarm).getStringSet("days", null)

    assertEquals(POPULATED_SUMMARIES + ("alarm" to "Unavailable"), load(fixture))
  }

  @Test fun wrongTypedTimersMakeOnlyTimersUnavailable() {
    val fixture = Fixture(populated = true)
    doThrow(ClassCastException("timers contains a boolean"))
        .`when`(fixture.timers).getString("timers", null)

    assertEquals(POPULATED_SUMMARIES + ("timers" to "Unavailable"), load(fixture))
  }

  @Test fun wrongTypedCamerasMakeOnlyCameraUnavailable() {
    val fixture = Fixture(populated = true)
    doThrow(ClassCastException("cameras contains an integer"))
        .`when`(fixture.cameras).getString("cameras", null)

    assertEquals(POPULATED_SUMMARIES + ("camera" to "Unavailable"), load(fixture))
  }

  @Test fun notesReadOrPreferenceAcquisitionFailurePreservesEarlierSummaries() {
    val readFailure = Fixture(populated = true)
    doThrow(ClassCastException("text_note contains an integer"))
        .`when`(readFailure.notes).getString("text_note", "")
    assertEquals(POPULATED_SUMMARIES + ("notes" to "Unavailable"), load(readFailure))

    val acquisitionFailure = Fixture(populated = true)
    doThrow(SecurityException("Notes preferences unavailable"))
        .`when`(acquisitionFailure.context)
        .getSharedPreferences("immortal_notes", Context.MODE_PRIVATE)
    assertEquals(POPULATED_SUMMARIES + ("notes" to "Unavailable"), load(acquisitionFailure))
  }

  @Test fun malformedJsonRetainsExistingConfigEmptyFallbacks() {
    val timers = Fixture(populated = true)
    `when`(timers.timers.getString("timers", null)).thenReturn("not-json")
    assertEquals(POPULATED_SUMMARIES + ("timers" to "Ready when you are"), load(timers))

    val countdowns = Fixture(populated = true)
    `when`(countdowns.countdowns.getString("events", null)).thenReturn("not-json")
    org.mockito.Mockito.mockStatic(android.util.Log::class.java).use {
      assertEquals(POPULATED_SUMMARIES + ("countdowns" to "Add a date"), load(countdowns))
    }

    val cameras = Fixture(populated = true)
    `when`(cameras.cameras.getString("cameras", null)).thenReturn("not-json")
    assertEquals(POPULATED_SUMMARIES + ("camera" to "No cameras yet"), load(cameras))
  }

  @Test fun multipleReadFailuresPreserveEverySuccessfulFeature() {
    val fixture = Fixture(populated = true)
    doThrow(ClassCastException("events contains an integer"))
        .`when`(fixture.countdowns).getString("events", null)
    doThrow(ClassCastException("text_note contains an integer"))
        .`when`(fixture.notes).getString("text_note", "")

    assertEquals(
        mapOf(
            "alarm" to "07:05 · Once",
            "timers" to ToolsSummaryText.timers(1, 1001L, paused = 0, use24 = true),
            "countdowns" to "Unavailable",
            "camera" to "1 camera",
            "notes" to "Unavailable",
        ),
        load(fixture),
    )
  }

  @Test fun cancellationFromEveryFeatureEscapesWithItsIdentityIntact() {
    val boundaries: List<Pair<String, (Fixture, CancellationException) -> Unit>> = listOf(
        "alarm days" to { fixture, cancelled ->
          doThrow(cancelled).`when`(fixture.alarm).getStringSet("days", null)
          Unit
        },
        "timers" to { fixture, cancelled ->
          doThrow(cancelled).`when`(fixture.timers).getString("timers", null)
          Unit
        },
        "countdown events" to { fixture, cancelled ->
          doThrow(cancelled).`when`(fixture.countdowns).getString("events", null)
          Unit
        },
        "cameras" to { fixture, cancelled ->
          doThrow(cancelled).`when`(fixture.cameras).getString("cameras", null)
          Unit
        },
        "note text" to { fixture, cancelled ->
          doThrow(cancelled).`when`(fixture.notes).getString("text_note", "")
          Unit
        },
        "preference acquisition" to { fixture, cancelled ->
          doThrow(cancelled).`when`(fixture.context)
              .getSharedPreferences("immortal_countdown", Context.MODE_PRIVATE)
          Unit
        },
    )
    boundaries.forEach { (name, inject) ->
      val fixture = Fixture(populated = true)
      val cancelled = CancellationException("Cancelled during $name")
      inject(fixture, cancelled)
      try {
        load(fixture)
        fail("$name cancellation must escape instead of returning summaries")
      } catch (actual: CancellationException) {
        assertSame(name, cancelled, actual)
      }
    }
  }

  /** The household list is read from disk once per process; every load here starts like a new one. */
  private fun forgetSharedTimers() =
      SharedTimers::class.java.getDeclaredField("loaded").apply { isAccessible = true }.setBoolean(null, false)

  private fun load(fixture: Fixture): Map<String, String> =
      try {
        forgetSharedTimers()
        // This suite owns the five preference-backed summaries; the live ones (call roster,
        // caches, reminders) are worded and tested in ToolsSummaryTextTest.
        org.mockito.Mockito.mockStatic(android.text.format.DateFormat::class.java).use {
          ApprovedToolsSummaries.load(fixture.context, nowMillis = NOW).filterKeys { it in PREFERENCE_BACKED }
        }
      } finally {
        forgetSharedTimers()
        fixture.verifyNoPreferenceEdits()
      }

  private data class HealthyCase(
      val name: String,
      val configure: (Fixture) -> Unit,
      val expected: Map<String, String>,
  )

  private class Fixture(populated: Boolean = false) {
    val context = mock(Context::class.java)
    val alarm = mock(SharedPreferences::class.java)
    val timers = mock(SharedPreferences::class.java)
    val countdowns = mock(SharedPreferences::class.java)
    val cameras = mock(SharedPreferences::class.java)
    val notes = mock(SharedPreferences::class.java)

    init {
      `when`(context.getSharedPreferences("immortal_alarm", Context.MODE_PRIVATE)).thenReturn(alarm)
      val empty = ScreensaverTestPrefs() // built first: it stubs a mock of its own
      val clock24 = ScreensaverTestPrefs(mapOf("clock_format" to ImmortalSettings.CLOCK_24))
      // The alarm card reads every alarm, a pending snooze and the household's clock format.
      `when`(context.getSharedPreferences("immortal_alarms_more", Context.MODE_PRIVATE)).thenReturn(empty)
      `when`(context.getSharedPreferences("immortal_alarm_ledger", Context.MODE_PRIVATE)).thenReturn(empty)
      `when`(context.getSharedPreferences("immortal_alarm_skip_setting", Context.MODE_PRIVATE)).thenReturn(empty)
      `when`(context.getSharedPreferences("immortal_shared_timers", Context.MODE_PRIVATE)).thenReturn(empty)
      `when`(context.getSharedPreferences("immortal_settings", Context.MODE_PRIVATE))
          .thenReturn(clock24)
      `when`(context.getSharedPreferences("immortal_timers", Context.MODE_PRIVATE)).thenReturn(timers)
      `when`(context.getSharedPreferences("immortal_countdown", Context.MODE_PRIVATE)).thenReturn(countdowns)
      `when`(context.getSharedPreferences("immortal_cameras", Context.MODE_PRIVATE)).thenReturn(cameras)
      `when`(context.getSharedPreferences("immortal_notes", Context.MODE_PRIVATE)).thenReturn(notes)

      // Exact getters/defaults used by the real Config APIs, including fields not displayed.
      `when`(alarm.getStringSet("days", null)).thenReturn(null)
      `when`(alarm.getBoolean("enabled", false)).thenReturn(populated)
      `when`(alarm.getInt("hour", 7)).thenReturn(7)
      `when`(alarm.getInt("minute", 0)).thenReturn(if (populated) 5 else 0)
      `when`(alarm.getString("label", "Alarm")).thenReturn("Alarm")
      `when`(timers.getString("timers", null)).thenReturn(if (populated) ONE_RUNNING_TIMER else null)
      `when`(countdowns.getString("events", null)).thenReturn(if (populated) SAVED_EVENTS else null)
      `when`(cameras.getString("cameras", null)).thenReturn(if (populated) SAVED_CAMERAS else null)
      `when`(notes.getString("text_note", "")).thenReturn(if (populated) "Buy milk" else "")
    }

    fun verifyNoPreferenceEdits() {
      listOf(alarm, timers, countdowns, cameras, notes).forEach { verify(it, never()).edit() }
    }
  }

  private companion object {
    const val NOW = 1_000L
    val PREFERENCE_BACKED = setOf("alarm", "timers", "countdowns", "camera", "notes")
    // NOW is 1 Jan 1970: the yearly Birthday on 2 Jan is next; the 2026 trip is further away.
    // A getter: the time label must be formatted after @Before pins the zone.
    val POPULATED_SUMMARIES get() = mapOf(
        "alarm" to "07:05 · Once",
        "timers" to ToolsSummaryText.timers(1, 1001L, paused = 0, use24 = true),
        "countdowns" to "Birthday tomorrow",
        "camera" to "1 camera",
        "notes" to "A note is waiting",
    )
    const val ONE_RUNNING_TIMER = """[
      {"id":"past","label":"Past","dur":1000,"end":999},
      {"id":"due","label":"Due","dur":1000,"end":1000},
      {"id":"live","label":"Live","dur":1000,"end":1001}
    ]"""
    const val TWO_RUNNING_TIMERS = """[
      {"id":"past","label":"Past","dur":1000,"end":999},
      {"id":"due","label":"Due","dur":1000,"end":1000},
      {"id":"live","label":"Live","dur":1000,"end":1001},
      {"id":"other","label":"Other","dur":1000,"end":2000}
    ]"""
    const val NO_RUNNING_TIMERS = """[
      {"id":"past","label":"Past","dur":1000,"end":999},
      {"id":"due","label":"Due","dur":1000,"end":1000}
    ]"""
    const val SAVED_EVENTS = """[
      {"id":1,"label":"Birthday","emoji":"Cake","month":1,"day":2,"year":0},
      {"id":2,"label":"Trip","emoji":"Travel","month":10,"day":15,"year":2026}
    ]"""
    const val SAVED_CAMERAS = """[
      {"id":1,"name":"Door","url":"rtsp://camera.local/live"},
      {"id":2,"name":"Blank","url":"  "},
      {"id":3,"name":"Missing URL"}
    ]"""
  }
}
