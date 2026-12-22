/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A smoke, leak, gas or CO takeover against every timed darkness, and against another one arriving. */
class CriticalNightTest {
  private val device = AlarmTestDevice()
  private val household = ScreenOwner.cards

  @Before @After fun clear() {
    ScreenOwner.cards = emptyList(); CriticalTakeover.set(null, false); AlarmRinging.dismissForTest(); ScreenOwner.cards = household
  }

  private fun minute(delta: Int): Int = Calendar.getInstance().let {
    Math.floorMod(it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) + delta, 24 * 60)
  }

  private fun window(from: Int, until: Int, vararg more: Pair<String, Any?>) = device.put("immortal_screensaver",
      "enabled" to true, "overnight_enabled" to true, "overnight_night_clock" to false, "presence_mode" to FrameMode.ALWAYS_ON.name,
      "overnight_start_min" to minute(from), "overnight_end_min" to minute(until), *more)
  private fun night(vararg more: Pair<String, Any?>) = window(-60, 60, *more)
  private fun day(vararg more: Pair<String, Any?>) = window(-300, -200, *more)

  private fun alone(block: AlarmTestDevice.() -> Unit) = device.use {
    ScreenOwner.cards = emptyList()
    interactive = true
    SleepScheduler.onScreenOn(context); SleepScheduler.onLeftLauncher()
    block()
    SleepScheduler.onLeftLauncher()
  }

  private fun AlarmTestDevice.goDark() { SleepScheduler.onWindowStart(context); interactive = false; effects.clear() }
  private fun AlarmTestDevice.alertUp() { CriticalTakeover.set(context, true); interactive = true }
  private fun AlarmTestDevice.alertOver(attended: Boolean) = CriticalTakeover.set(context, false, attended)

  @Test fun nothingTimedDarkensTheScreenDuringTheAlert() = alone {
    night("idle_sleep_min" to 30, "sleep_timer_enabled" to true)
    goDark(); alertUp()
    SleepScheduler.onIdleElapsed(context)
    SleepScheduler.onSleepTimerElapsed(context)
    SleepScheduler.onWindowStart(context)
    SleepScheduler.darkenForWindow(context)
    assertTrue("$effects", effects.isEmpty())
    alertOver(attended = false)
    assertEquals("the dark night comes back", listOf("lock"), effects)
    SleepScheduler.cancelSleepTimer(context)
  }

  @Test fun aWindowThatStartsDuringTheAlertIsAppliedAfterIt() {
    alone { day(); alertUp(); night(); SleepScheduler.onWindowStart(context); assertTrue(effects.isEmpty())
      alertOver(attended = false); assertEquals(listOf("lock"), effects) }
    device.effects.clear()
    alone { day(); alertUp(); night("overnight_night_clock" to true); SleepScheduler.onWindowStart(context)
      assertTrue(effects.isEmpty()); alertOver(attended = false)
      assertEquals("the night clock", listOf("wake", "activity"), effects) }
  }

  @Test fun whoeverAnsweredKeepsTheScreenForASession() = alone {
    night(); goDark(); alertUp(); alertOver(attended = true)
    SleepScheduler.handleRedreamDuringOvernight(context)
    assertTrue("$effects", effects.isEmpty())
  }

  @Test fun aWindowThatEndsDuringAnUnansweredAlertStillGetsItsMorningFrame() {
    alone { night(); goDark(); alertUp(); day(); SleepScheduler.onWindowEnd(context)
      assertTrue(effects.isEmpty()); alertOver(attended = false); assertEquals(listOf("wake", "activity"), effects) }
    device.effects.clear()
    alone { night(); goDark(); alertUp(); day(); SleepScheduler.onWindowEnd(context); alertOver(attended = true)
      assertTrue("nothing opens over whoever answered", effects.isEmpty()) }
  }

  @Test fun aScreenInUseAtNightIsLeftAsItWas() = alone {
    night(); alertUp(); alertOver(attended = false)
    assertTrue("$effects", effects.isEmpty())
  }

  @Test fun theNightWaitsForBothTheAlarmAndTheAlert() = alone {
    night(); goDark()
    AlarmRinging.started(0, "Alarm"); SleepScheduler.onWakingStarted(context); alertUp()
    AlarmRinging.dismissForTest(); ScreenOwner.ownerEnded(context, attended = false)
    assertTrue("the alert is still up", effects.isEmpty())
    alertOver(attended = false)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun theIdleCountStartsOverAfterTheAlert() = alone {
    day("idle_sleep_min" to 30)
    SleepScheduler.onScreensaverStarted(context)
    alertUp()
    assertTrue(armed.values.none { it.action == SleepScheduler.ACTION_IDLE })
    elapsedMs += 600_000L
    alertOver(attended = false)
    assertEquals(elapsedMs + 30 * 60_000L, armed.values.single { it.action == SleepScheduler.ACTION_IDLE }.atMs)
  }

  // ----- a second critical alert

  private fun alert(entity: String, since: Long = 1L, severity: CcSeverity = CcSeverity.CRITICAL) =
      CcAlert("$entity@$since", severity, CcKind.SMOKE, entity, entity, "Check it", since, CcAlertAction.VIEW, "smoke")
  private fun arriving(vararg alerts: CcAlert) = alerts.fold(null as CcBannerHold.Entry?) { held, a -> CcBannerHold.arriving(held, a, takeover = true) }!!
  private val nothingOver: (CcAlert) -> Boolean = { false }

  @Test fun theFirstCriticalComesBackAfterTheSecond() {
    val both = arriving(alert("smoke.hall"), alert("co.garage"))
    assertEquals("co.garage", both.alert.entityId)
    val back = CcBannerHold.following(both, nothingOver)!!
    assertEquals("smoke.hall", back.alert.entityId)
    assertTrue(back.takeover)
    assertNull("each comes back once", CcBannerHold.following(back, nothingOver))
  }

  @Test fun severalUnansweredCriticalsComeBackNewestFirstUnlessCleared() {
    val three = arriving(alert("a"), alert("b"), alert("c"))
    assertEquals(listOf("b", "a"), generateSequence(CcBannerHold.following(three, nothingOver)) {
      CcBannerHold.following(it, nothingOver) }.map { it.alert.entityId }.toList())
    assertEquals("a", CcBannerHold.following(three) { it.entityId == "b" }!!.alert.entityId)
    assertNull(CcBannerHold.following(three) { true })
  }

  @Test fun theSameSensorAgainIsOneAlertAndLesserOnesAreNotKept() {
    assertTrue(arriving(alert("a", 1L), alert("a", 2L)).earlier.isEmpty())
    val banner = CcBannerHold.arriving(null, alert("door", severity = CcSeverity.WARNING), takeover = false)
    assertTrue(CcBannerHold.arriving(banner, alert("a"), takeover = true).earlier.isEmpty())
  }

  @Test fun onlyASensorKnownToBeClearIsOver() {
    val a = alert("a")
    fun over(live: Boolean, state: String?, dismissed: Boolean = false) =
        CcBannerHold.over(a, live, state?.let { CcEntity("a", it) }, dismissed)
    assertTrue(over(live = true, state = "off"))
    assertFalse(over(live = true, state = "on"))
    assertFalse("the connection is down", over(live = false, state = "off"))
    assertFalse("the sensor stopped answering", over(live = true, state = "unavailable"))
    assertFalse("seen only by another Portal", over(live = true, state = null))
    assertTrue(over(live = false, state = null, dismissed = true))
  }

  @Test fun theUnansweredOnesSurviveAnUpdate() {
    val both = arriving(alert("a"), alert("b"))
    assertEquals(both, CcBannerHold.decode(CcBannerHold.encode(both)))
    assertTrue(CcBannerHold.decode(CcBannerHold.encode(both).apply { remove("earlier") })!!.earlier.isEmpty())
  }
}
