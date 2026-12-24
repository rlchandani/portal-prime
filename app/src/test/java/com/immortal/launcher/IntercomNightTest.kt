/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import com.immortal.launcher.SleepScheduler.RestNow
import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The intercom at night beside alarms, the dark window and critical alerts. */
class IntercomNightTest {
  private val device = AlarmTestDevice()
  private val household = ScreenOwner.cards
  private val intercom = LanAudioSessions()

  @Before @After fun clear() {
    intercom.stop()
    ScreenOwner.cards = emptyList(); CriticalTakeover.set(null, false); ScreenOwner.cards = household
  }

  private fun night(vararg more: Pair<String, Any?>) {
    val now = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
    device.put("immortal_screensaver", "enabled" to true, "overnight_enabled" to true, "overnight_night_clock" to false,
        "presence_mode" to FrameMode.ALWAYS_ON.name, "overnight_start_min" to Math.floorMod(now - 60, 1440),
        "overnight_end_min" to Math.floorMod(now + 60, 1440), *more)
  }

  private fun atNight(vararg more: Pair<String, Any?>, block: AlarmTestDevice.() -> Unit) = device.use {
    ScreenOwner.cards = emptyList()
    interactive = true
    SleepScheduler.onScreenOn(context); SleepScheduler.onLeftLauncher()
    night(*more)
    intercom.start()
    effects.clear()
    block()
    SleepScheduler.onLeftLauncher()
  }

  @Test fun theNightWaitsForTheIntercomAndComesWhenItEnds() {
    for (clock in listOf(false, true)) atNight("overnight_night_clock" to clock) {
      SleepScheduler.onWindowStart(context)
      assertTrue("clock=$clock $effects", effects.isEmpty())
      intercom.stop()
      SleepScheduler.onWindowStart(context)
      assertEquals(if (clock) listOf("wake", "activity") else listOf("lock"), effects)
    }
  }

  @Test fun aGasLeakDuringTheIntercomTakesTheScreenSoundsAndGivesItBack() {
    val gas = CcAlert("g", CcSeverity.CRITICAL, CcKind.SMOKE, "binary_sensor.g", "Gas detected", "", 0L, CcAlertAction.VIEW, "gas")
    val decision = CcBannerPolicy.decide(gas, ControlCenterConfig.Settings(bannersListen = false), quietHours = true)
    assertEquals(CcBannerPolicy.Decision(CcBannerPolicy.Show.TAKEOVER, true), decision)
    for (clock in listOf(false, true)) atNight("overnight_night_clock" to clock) {
      CriticalTakeover.set(context, decision.show == CcBannerPolicy.Show.TAKEOVER)
      assertEquals("the alert comes first", ScreenOwner.Owner.CRITICAL, ScreenOwner.interrupting())
      SleepScheduler.onWindowStart(context)
      SleepScheduler.darkenForWindow(context)
      assertTrue("lit through the alert: $effects", effects.isEmpty())
      CriticalTakeover.set(context, false, attended = false)
      assertTrue("nobody answered, and the intercom still runs: $effects", effects.isEmpty())
      intercom.stop()
      SleepScheduler.onWindowStart(context)
      assertEquals("then the night", if (clock) listOf("wake", "activity") else listOf("lock"), effects)
    }
  }

  @Test fun aSleepTimerWaitsForTheIntercomAndComesWhenItEnds() = device.use {
    put("immortal_screensaver", "enabled" to true, "sleep_timer_enabled" to true, "pause_audio_on_sleep" to false,
        "close_app_on_sleep" to false)
    intercom.start()
    SleepScheduler.onSleepTimerElapsed(context)
    assertTrue("the broadcast goes on: $effects", effects.isEmpty())
    assertTrue("asked again later", SleepScheduler.sleepTimerEndsAtMs > System.currentTimeMillis())
    intercom.stop()
    SleepScheduler.onSleepTimerElapsed(context)
    assertTrue("$effects", "lock" in effects)
    assertEquals(0L, SleepScheduler.sleepTimerEndsAtMs)
  }

  /** A monitor that runs all night must not end in a dark screen at breakfast. */
  @Test fun aSleepTimerGivesUpWhenTheIntercomGoesOnAndOn() = device.use {
    put("immortal_screensaver", "enabled" to true, "sleep_timer_enabled" to true, "sleep_timer_min" to 30)
    SleepScheduler.cancelSleepTimer(context)
    intercom.start()
    repeat(SleepScheduler.MAX_SLEEP_TIMER_RETRIES) { SleepScheduler.onSleepTimerElapsed(context) }
    assertTrue("still waiting", SleepScheduler.sleepTimerEndsAtMs > 0L)
    SleepScheduler.onSleepTimerElapsed(context)
    assertEquals("given up", 0L, SleepScheduler.sleepTimerEndsAtMs)
    assertTrue("$effects", "lock" !in effects)
  }

  @Test fun anAlarmComesBeforeTheIntercomAndBothBeforeTheRest() {
    assertEquals(RestNow.WAKING_FIRST, SleepScheduler.classifyRest(waking = true, intercomLive = true))
    assertEquals(RestNow.WAKING_FIRST, SleepScheduler.classifyRest(waking = true, intercomLive = false))
    assertEquals(RestNow.INTERCOM_FIRST, SleepScheduler.classifyRest(waking = false, intercomLive = true))
    assertEquals(RestNow.REST, SleepScheduler.classifyRest(waking = false, intercomLive = false))
  }

  @Test fun anAlarmOverThePageLeavesAReasonNotSilence() {
    assertNull(IntercomNight.interrupted(IntercomMode.IDLE))
    listOf(IntercomMode.LISTENING, IntercomMode.CONNECTING).forEach { assertEquals(IntercomNight.LISTENING_STOPPED, IntercomNight.interrupted(it)) }
    listOf(IntercomMode.BROADCAST, IntercomMode.STARTING_BROADCAST).forEach { assertEquals(IntercomNight.BROADCAST_STOPPED, IntercomNight.interrupted(it)) }
  }
}
