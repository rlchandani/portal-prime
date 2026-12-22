/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The night: clock changes, daylight saving, a touch at 3am, the photo frame switched off, and alarms inside it. */
class NightBehaviourTest {
  private val device = AlarmTestDevice()
  private val minuteMs = 60_000L

  private fun minute(delta: Int): Int = Calendar.getInstance().let {
    Math.floorMod(it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) + delta, 24 * 60)
  }

  private fun window(from: Int, until: Int, vararg more: Pair<String, Any?>) = device.put("immortal_screensaver",
      "enabled" to true, "overnight_enabled" to true, "overnight_night_clock" to false, "presence_mode" to FrameMode.ALWAYS_ON.name,
      "overnight_start_min" to minute(from), "overnight_end_min" to minute(until), *more)

  private fun night(vararg more: Pair<String, Any?>) = window(-60, 60, *more)
  private fun day() = window(-300, -200)

  @Test fun aStartAlarmOutsideTheWindowDoesNotBlankTheScreen() = device.use {
    window(60, 120) // the zone moved west: the alarm armed for the old zone fires hours early
    SleepScheduler.onWindowStart(context)
    assertFalse("lock" in effects)
  }

  @Test fun equalTimesNeverBlankTheScreen() = device.use {
    window(0, 0)
    SleepScheduler.onWindowStart(context)
    assertFalse("lock" in effects)
  }

  @Test fun aClockChangeActsOnlyWhenItCrossesTheWindow() = device.use {
    day(); SleepScheduler.applyOvernightNow(context); effects.clear()
    SleepScheduler.onClockChanged(context)
    assertTrue("still day: nothing happens", effects.isEmpty())
    night(); SleepScheduler.onClockChanged(context)
    assertEquals(listOf("lock"), effects)
    SleepScheduler.onClockChanged(context)
    assertEquals("still night: someone using the screen keeps it", listOf("lock"), effects)
    interactive = false
    day(); SleepScheduler.onClockChanged(context)
    assertEquals(listOf("lock", "wake", "activity"), effects)
  }

  @Test fun theWindowBoundariesFollowTheRulesOfEachDayAcrossDaylightSaving() {
    val zone = TimeZone.getTimeZone("America/Los_Angeles")
    fun at(m: Int, d: Int, h: Int, min: Int) = Calendar.getInstance(zone).apply { clear(); set(2027, m - 1, d, h, min, 0) }
    // Spring forward, 14 March: 02:30 doesn't exist that day, and is 02:30 again the next.
    assertEquals(at(3, 14, 3, 30).timeInMillis, SleepScheduler.nextOvernightBoundary(150, at(3, 14, 0, 0)))
    assertEquals(at(3, 15, 2, 30).timeInMillis, SleepScheduler.nextOvernightBoundary(150, at(3, 14, 4, 0)))
    // The night is an hour shorter in spring and an hour longer in autumn, never a day out.
    fun nightLength(m: Int, d: Int): Long = at(m, d, 22, 0).let { start ->
      SleepScheduler.nextOvernightBoundary(7 * 60, start) - start.timeInMillis
    }
    assertEquals(8 * 60 * minuteMs, nightLength(3, 13))
    assertEquals(10 * 60 * minuteMs, nightLength(11, 6))
  }

  @Test fun theOvernightWindowStopsWithThePhotoFrame() = device.use {
    night("enabled" to false)
    assertFalse(SleepScheduler.isOvernightNow(context))
    SleepScheduler.scheduleOvernight(context)
    assertTrue(armed.isEmpty())
    SleepScheduler.onWindowStart(context)
    assertFalse("lock" in effects)
  }

  @Test fun aTouchAtNightLendsTheScreenForASession() = device.use {
    night()
    SleepScheduler.onLeftLauncher()
    SleepScheduler.handleRedreamDuringOvernight(context)
    assertEquals("nobody there: dark again at once", listOf("lock"), effects)
    SleepScheduler.onFrameLit(context)
    SleepScheduler.handleRedreamDuringOvernight(context)
    assertEquals("a session is running; its end turns the screen off", listOf("lock"), effects)
    SleepScheduler.onLeftLauncher()
  }

  @Test fun theIdleScreenOffIsArmedAgainAfterEachWake() = device.use {
    window(-300, -200, "idle_sleep_min" to 30)
    SleepScheduler.onScreensaverStarted(context)
    val idle = armed.values.single { it.action == SleepScheduler.ACTION_IDLE }
    armed.clear(); elapsedMs = idle.atMs // delivered
    SleepScheduler.onIdleElapsed(context)
    assertTrue("lock" in effects)
    SleepScheduler.onFrameLit(context)
    assertEquals(elapsedMs + 30 * minuteMs, armed.values.single { it.action == SleepScheduler.ACTION_IDLE }.atMs)
  }

  @Test fun theWindowWaitsForAnAlarmThenGoesDark() = device.use {
    night()
    AlarmRinging.started(0, "Alarm")
    SleepScheduler.onWindowStart(context)
    SleepScheduler.darkenForWindow(context)
    assertFalse("lock" in effects)
    AlarmRinging.unanswered(context, AlarmRinging.current()!!)
    assertTrue("nobody answered: back to dark", "lock" in effects)
  }

  @Test fun anAnsweredAlarmAtNightLeavesTheScreenForASession() = device.use {
    night()
    SleepScheduler.onLeftLauncher()
    AlarmRinging.started(0, "Alarm")
    AlarmRinging.dismiss(context)
    SleepScheduler.handleRedreamDuringOvernight(context)
    assertFalse("lock" in effects)
    SleepScheduler.onLeftLauncher()
  }

  @Test fun aSleepTimerIsRememberedAcrossARestart() = device.use {
    val now = System.currentTimeMillis()
    put("immortal_sleep_timer", "ends_at" to now + 5 * minuteMs)
    SleepScheduler.restoreSleepTimer(context, now)
    assertEquals(now + 5 * minuteMs, SleepScheduler.sleepTimerEndsAtMs)
    assertEquals(now + 5 * minuteMs, armed.values.single().atMs)
    SleepScheduler.cancelSleepTimer(context)
    assertTrue(armed.isEmpty())
    SleepScheduler.restoreSleepTimer(context, now)
    assertEquals(0L, SleepScheduler.sleepTimerEndsAtMs)
  }

  @Test fun theNightPageSaysWhyTheScreenStaysOn() {
    val s = ScreensaverConfig.Settings(enabled = true, overnightEnabled = true, overnightStartMin = 60, overnightEndMin = 60)
    assertEquals(2, nightNotes(s, screenOffAllowed = false).size)
    assertTrue(nightNotes(s.copy(overnightEndMin = 90), screenOffAllowed = true).isEmpty())
  }

  @Test fun theWakeLightChimeIsNeverSilent() {
    assertEquals(0.3f, WakeLightState.chimeVolume(0), 0f)
    assertEquals(0.1f, WakeLightState.chimeVolume(10), 0f)
    assertEquals(1f, WakeLightState.chimeVolume(100), 0f)
  }

  @Test fun theWakeLightCarriesOnAfterTheScreenIsRebuiltAndChimesOnce() {
    val light = WakeLightState.started(20, chime = true, now = 0L)
    assertEquals(0.5f, WakeLightState.progress(light, 10 * minuteMs), 0.001f)
    assertEquals(1f, WakeLightState.progress(light, 45 * minuteMs), 0f)
    assertFalse(WakeLightState.takeChime(light, 0.8f))
    assertTrue(WakeLightState.takeChime(light, 0.9f))
    assertFalse(WakeLightState.takeChime(light, 1f))
    WakeLightState.ended()
  }

  @Test fun theFullScreenAlarmPermissionIsDeclared() {
    val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }
    assertTrue("android.permission.USE_FULL_SCREEN_INTENT" in manifest.readText())
  }
}
