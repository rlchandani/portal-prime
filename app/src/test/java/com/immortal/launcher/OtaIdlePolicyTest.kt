/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaIdlePolicyTest {
  private val minute = 60_000L
  /** 03:00, nobody around, nothing playing: the ideal moment. */
  private val idleNight = OtaIdleSignals(musicPlaying = false, inCall = false, routineOnScreen = false,
      sinceTouchMs = null, minuteOfDay = 3 * 60, quietHours = false, pendingForMs = 0)

  private fun wait(s: OtaIdleSignals, manual: Boolean = false) = OtaIdlePolicy.waitReason(s, manual)

  @Test fun idleNightInstalls() = assertNull(wait(idleNight))

  @Test fun activityBlocksAutoInstall() {
    assertEquals(OtaWait.MUSIC, wait(idleNight.copy(musicPlaying = true)))
    assertEquals(OtaWait.CALL, wait(idleNight.copy(inCall = true)))
    assertEquals(OtaWait.ROUTINE, wait(idleNight.copy(routineOnScreen = true)))
    assertEquals(OtaWait.RECENT_TOUCH, wait(idleNight.copy(sinceTouchMs = 9 * minute)))
    assertNull(wait(idleNight.copy(sinceTouchMs = 10 * minute)))
  }

  @Test fun anAlarmNearbyHoldsAnUpdateHoweverLongItHasWaited() {
    assertEquals(OtaWait.ALARM, wait(idleNight.copy(alarmNear = true)))
    assertEquals(OtaWait.ALARM, wait(idleNight.copy(alarmNear = true, pendingForMs = OtaConstants.WINDOW_GRACE_MS * 2)))
    assertNull(wait(idleNight.copy(alarmNear = true), manual = true))
  }

  @Test fun aBroadcastingPortalWaitsLikeOneInACall() = AlarmTestDevice().use {
    DreamPolicy.inStockHandoff = false // whatever an earlier test left
    val sessions = LanAudioSessions()
    assertFalse(OtaDevice.signals(context, 0L).inCall)
    sessions.start()
    try {
      assertTrue("a baby monitor makes no sound here", OtaDevice.signals(context, 0L).inCall)
      assertTrue("a fresh one also holds an update that has long waited",
          OtaDevice.signals(context, OtaConstants.WINDOW_GRACE_MS * 2).inCall)
    } finally {
      sessions.stop()
    }
    assertFalse(OtaDevice.signals(context, 0L).inCall)
  }

  @Test fun aStuckIntercomSessionCannotHoldUpdatesForEver() {
    val grace = OtaConstants.WINDOW_GRACE_MS
    assertFalse(OtaIdlePolicy.intercomHolds(null, 0L))
    assertTrue(OtaIdlePolicy.intercomHolds(grace - 1, grace * 2))
    assertTrue(OtaIdlePolicy.intercomHolds(grace * 2, grace - 1))
    assertFalse(OtaIdlePolicy.intercomHolds(grace, grace))
  }

  /** The updater asks with whatever is newest that day; only the installed version matters to the count. */
  @Test fun aReleaseADayStillReachesTheGrace() {
    val day = 24 * 60 * minute
    var saved: OtaPending? = null
    fun pendingOn(dayNumber: Int, installed: Long = 10L) =
        OtaPending.at(saved, installed, dayNumber * day).also { saved = it }.forMs(dayNumber * day)
    assertEquals(listOf(0L, day, 2 * day, 3 * day), (1..4).map { pendingOn(it) })
    assertFalse("a stuck intercom no longer holds it", OtaIdlePolicy.intercomHolds(3 * day, pendingOn(4)))
    assertNull("nor does the window, after a monitor that ran every night",
        wait(idleNight.copy(minuteOfDay = 12 * 60, pendingForMs = pendingOn(4))))
    assertEquals("installed: the next one starts anew", 0L, pendingOn(5, installed = 14L))
    assertEquals("the clock went back", 0L, pendingOn(2, installed = 14L))
    assertEquals(day, pendingOn(3, installed = 14L))
  }

  @Test fun manualUpdateBypassesIdle() {
    val busy = idleNight.copy(musicPlaying = true, inCall = true, routineOnScreen = true,
        sinceTouchMs = 0, minuteOfDay = 12 * 60)
    assertNull(wait(busy, manual = true))
  }

  @Test fun installWindowIsTwoToFiveOrQuietHours() {
    assertNull(wait(idleNight.copy(minuteOfDay = 2 * 60)))
    assertNull(wait(idleNight.copy(minuteOfDay = 5 * 60 - 1)))
    assertEquals(OtaWait.INSTALL_WINDOW, wait(idleNight.copy(minuteOfDay = 5 * 60)))
    assertEquals(OtaWait.INSTALL_WINDOW, wait(idleNight.copy(minuteOfDay = 2 * 60 - 1)))
    assertNull(wait(idleNight.copy(minuteOfDay = 23 * 60, quietHours = true)))
  }

  @Test fun aLongPendingUpdateNoLongerWaitsForTheWindow() {
    val noon = idleNight.copy(minuteOfDay = 12 * 60)
    assertEquals(OtaWait.INSTALL_WINDOW, wait(noon.copy(pendingForMs = OtaConstants.WINDOW_GRACE_MS - 1)))
    assertNull(wait(noon.copy(pendingForMs = OtaConstants.WINDOW_GRACE_MS)))
    assertEquals(OtaWait.MUSIC, wait(noon.copy(pendingForMs = OtaConstants.WINDOW_GRACE_MS, musicPlaying = true)))
  }

  @Test fun fetchIsDueAtStartThenEverySixHours() {
    assertTrue(OtaSchedule.fetchDue(lastFetchElapsedMs = null, lastFetchFailed = false, nowElapsedMs = 5))
    assertFalse(OtaSchedule.fetchDue(0, false, OtaConstants.CHECK_INTERVAL_MS - 1))
    assertTrue(OtaSchedule.fetchDue(0, false, OtaConstants.CHECK_INTERVAL_MS))
    assertFalse(OtaSchedule.fetchDue(0, true, OtaConstants.FAILED_CHECK_RETRY_MS - 1))
    assertTrue(OtaSchedule.fetchDue(0, true, OtaConstants.FAILED_CHECK_RETRY_MS))
  }
}
