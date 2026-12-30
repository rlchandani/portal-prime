/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.media.AudioManager
import com.immortal.launcher.SleepScheduler.RestNow
import java.io.File
import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** Turning the screen off ends a call: the night, the sleep timer and the idle screen-off wait for it, but not for ever. */
class CallKeepsScreenTest {
  private val device = AlarmTestDevice()
  private val minuteMs = 60_000L
  private var calls = CallState()

  @Before @After fun hangUp() {
    calls = CallState()
    CallInProgress.follow(calls)
  }

  private fun ring(id: String) {
    calls = CallMachine.reduce(calls, CallEvent.Dial(id, CallContact("kitchen", "Kitchen"), CallKind.CALL, video = true, now = 1_000L)).state
    CallInProgress.follow(calls)
    assertEquals(id, CallInProgress.id)
  }

  private fun night(vararg more: Pair<String, Any?>) {
    val now = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
    device.put("immortal_screensaver", "enabled" to true, "overnight_enabled" to true, "overnight_night_clock" to false,
        "presence_mode" to FrameMode.ALWAYS_ON.name, "overnight_start_min" to Math.floorMod(now - 60, 1440),
        "overnight_end_min" to Math.floorMod(now + 60, 1440), *more)
  }

  private fun day(vararg more: Pair<String, Any?>) =
      device.put("immortal_screensaver", "enabled" to true, "overnight_enabled" to false, *more)

  private fun portal(block: AlarmTestDevice.() -> Unit) = device.use {
    SleepScheduler.onScreenOn(context); SleepScheduler.onReturnedToApp(context)
    effects.clear()
    block()
    SleepScheduler.cancelSleepTimer(context); SleepScheduler.onReturnedToApp(context)
  }

  private fun AlarmTestDevice.idle() = armed.values.singleOrNull { it.action == SleepScheduler.ACTION_IDLE }

  /** Asks every five minutes, as the scheduler's own retries do, and returns the minutes until the screen changed. */
  private fun AlarmTestDevice.minutesUntilDark(ask: () -> Unit): Long {
    val start = elapsedMs
    repeat(100) {
      ask()
      if (effects.isNotEmpty()) return (elapsedMs - start) / minuteMs
      elapsedMs += 5 * minuteMs
    }
    throw AssertionError("the screen stayed on")
  }

  // ----- the night

  @Test fun theNightWaitsForARingingCallAndBeginsAfterIt() {
    for (clock in listOf(false, true)) {
      hangUp(); device.effects.clear()
      device.use {
        SleepScheduler.onScreenOn(context); effects.clear()
        night("overnight_night_clock" to clock)
        ring("night-$clock")
        SleepScheduler.onWindowStart(context)
        assertTrue("clock=$clock $effects", effects.isEmpty())
        hangUp()
        SleepScheduler.onWindowStart(context) // what the retry asks
        assertEquals(if (clock) listOf("wake", "activity") else listOf("lock"), effects)
        SleepScheduler.onLeftLauncher()
      }
    }
  }

  @Test fun theNightWaitsForACallOfAnotherApp() = portal {
    val audio = Mockito.mock(AudioManager::class.java)
    `when`(context.getSystemService(AudioManager::class.java)).thenReturn(audio)
    `when`(audio.mode).thenReturn(AudioManager.MODE_IN_COMMUNICATION)
    night()
    SleepScheduler.onWindowStart(context)
    assertTrue("$effects", effects.isEmpty())
    `when`(audio.mode).thenReturn(AudioManager.MODE_NORMAL)
    SleepScheduler.onWindowStart(context)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun aStuckCallDoesNotKeepTheScreenOnAllNight() = portal {
    night()
    ring("stuck-night")
    assertEquals(SleepScheduler.MAX_CALL_WAIT_MS / minuteMs, minutesUntilDark { SleepScheduler.onWindowStart(context) })
    assertEquals(listOf("lock"), effects)
  }

  @Test fun theNextCallIsWaitedForAfresh() = portal {
    night()
    ring("first")
    SleepScheduler.onWindowStart(context)
    hangUp() // nothing asks between the two calls
    elapsedMs += 24 * 60 * minuteMs
    ring("second")
    SleepScheduler.onWindowStart(context)
    assertTrue("$effects", effects.isEmpty())
  }

  @Test fun withoutACallTheNightBeginsAtOnce() = portal {
    night()
    SleepScheduler.onWindowStart(context)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun anAlarmAndTheIntercomComeBeforeTheCall() {
    assertEquals(RestNow.WAKING_FIRST, SleepScheduler.classifyRest(waking = true, intercomLive = false, callLive = true))
    assertEquals(RestNow.INTERCOM_FIRST, SleepScheduler.classifyRest(waking = false, intercomLive = true, callLive = true))
    assertEquals(RestNow.CALL_FIRST, SleepScheduler.classifyRest(waking = false, intercomLive = false, callLive = true))
  }

  // ----- the sleep timer

  private fun timer() = day("sleep_timer_enabled" to true, "pause_audio_on_sleep" to false, "close_app_on_sleep" to false)

  @Test fun theSleepTimerWaitsForACallAndGoesOffAfterIt() = portal {
    timer()
    ring("timer")
    SleepScheduler.onSleepTimerElapsed(context)
    assertTrue("$effects", effects.isEmpty())
    assertTrue("asked again later", SleepScheduler.sleepTimerEndsAtMs > System.currentTimeMillis())
    assertTrue(armed.values.any { it.action == SleepScheduler.ACTION_SLEEP_TIMER })
    hangUp()
    SleepScheduler.onSleepTimerElapsed(context)
    assertEquals(listOf("lock"), effects)
    assertEquals(0L, SleepScheduler.sleepTimerEndsAtMs)
  }

  @Test fun aStuckCallDoesNotSwallowTheSleepTimer() = portal {
    timer()
    ring("stuck-timer")
    assertEquals(SleepScheduler.MAX_CALL_WAIT_MS / minuteMs, minutesUntilDark { SleepScheduler.onSleepTimerElapsed(context) })
    assertEquals(listOf("lock"), effects)
  }

  // ----- the idle screen-off

  @Test fun anIdleCountFromBeforeTheCallNeitherEndsItNorDarkensWhatComesAfter() = portal {
    day("idle_sleep_min" to 30)
    SleepScheduler.onScreensaverStarted(context)
    ring("idle")
    SleepScheduler.onCallShown(context)
    SleepScheduler.onIdleElapsed(context)
    assertTrue("$effects", effects.isEmpty())
    assertEquals("asked again later", elapsedMs + 5 * minuteMs, idle()?.atMs)
    hangUp()
    SleepScheduler.onIdleElapsed(context)
    assertTrue("no frame is up, someone just hung up: $effects", effects.isEmpty())
    assertNull(idle())
  }

  @Test fun aFrameAfterTheCallStartsItsOwnCount() = portal {
    day("idle_sleep_min" to 30)
    SleepScheduler.onScreensaverStarted(context)
    SleepScheduler.onCallShown(context)
    SleepScheduler.onScreensaverStarted(context)
    assertEquals(elapsedMs + 30 * minuteMs, idle()?.atMs)
    SleepScheduler.onIdleElapsed(context)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun aStuckCallDoesNotSwitchTheIdleScreenOffOff() = portal {
    day("idle_sleep_min" to 30)
    SleepScheduler.onScreensaverStarted(context)
    ring("stuck-idle")
    SleepScheduler.onCallShown(context)
    assertEquals(SleepScheduler.MAX_CALL_WAIT_MS / minuteMs, minutesUntilDark { SleepScheduler.onIdleElapsed(context) })
  }

  @Test fun aCallWithoutAnIdleCountStartsNone() = portal {
    day("idle_sleep_min" to 30)
    SleepScheduler.onCallShown(context)
    assertNull(idle())
  }

  @Test fun withoutACallTheIdleScreenOffIsAsBefore() = portal {
    day("idle_sleep_min" to 30)
    SleepScheduler.onScreensaverStarted(context)
    SleepScheduler.onIdleElapsed(context)
    assertEquals(listOf("lock"), effects)
    assertNull(idle())
  }

  // ----- where the call state comes from

  @Test fun theCardAfterACallIsNotACall() {
    ring("over")
    calls = CallMachine.reduce(calls, CallEvent.HangUp(2_000L)).state
    CallInProgress.follow(calls)
    assertNull(CallInProgress.id)
  }

  /** The calling runtime needs a Looper, so only its text can show that it reports each state. */
  @Test fun theCallingRuntimeReportsEveryState() {
    fun source(name: String) = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.exists() }.resolve(name).readText()
    val calling = source("Calling.kt")
    assertEquals(1, Regex("mutableState\\.value = ").findAll(calling).count())
    assertTrue("CallInProgress.follow(s.state)" in calling)
    val present = source("CallingEffects.kt").substringAfter("private fun present(")
    assertTrue("before the frame goes, and its count with it",
        present.indexOf("onCallShown") in 0 until present.indexOf("dismissForNavigation"))
  }
}
