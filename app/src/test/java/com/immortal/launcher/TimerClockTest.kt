/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** A power cut while a timer runs, and a Portal that comes back with a wrong clock. */
class TimerClockTest {
  private val minute = 60_000L
  private val hour = 60 * minute
  private val end = 1_804_270_320_000L
  private val portal = TimerPortal(end - 8 * minute)

  private fun TimerPortal.state(id: String) = timer(id)?.state
  private fun TimerPortal.assertRings(id: String) = assertEquals(SharedTimerState.RINGING, state(id))
  private fun TimerPortal.assertRunsOn(timer: SharedTimer) {
    assertEquals(timer, timer(timer.id))
    assertTrue(told().isEmpty())
  }
  private fun TimerPortal.assertQuietlyOver(id: String) {
    assertTrue(timer(id)!!.let { it.state == SharedTimerState.DONE && it.settled })
    assertEquals(listOf("Pasta"), told())
    assertNull("nothing left to ring", armedAt(id))
  }

  /** Android sends the late alarm and the news of the clock in either order. */
  private fun TimerPortal.setClock(toMs: Long, id: String, alarmFirst: Boolean) {
    nowMs = toMs
    if (alarmFirst) deliver(id)
    setClock(toMs)
    deliver(id)
  }

  @Test fun behindAndSetLongAfterTheEnd() = portal.use {
    for ((id, alarmFirst) in listOf("c1000001" to true, "c1000002" to false)) {
      nowMs = end - 8 * minute
      running(id, "Pasta", end)
      boot(end - 20 * hour)
      setClock(end + 3 * hour, id, alarmFirst)
      assertQuietlyOver(id)
      device.prefs("immortal_ended_timers").edit().clear().commit()
    }
  }

  @Test fun behindForLongerThanTheWaitAndThenSet() = portal.use {
    for ((id, alarmFirst) in listOf("c2000001" to true, "c2000002" to false)) {
      nowMs = end - 8 * minute
      val pasta = running(id, "Pasta", end)
      boot(end - 20 * hour)
      nobodySetsTheClock()
      assertRunsOn(pasta)
      assertEquals(end, armedAt(id))
      setClock(end + 3 * hour, id, alarmFirst)
      assertQuietlyOver(id)
      device.prefs("immortal_ended_timers").edit().clear().commit()
    }
  }

  @Test fun behindAndSetAMomentAfterTheEndStillRings() = portal.use {
    for ((id, alarmFirst) in listOf("c3000001" to true, "c3000002" to false)) {
      nowMs = end - 8 * minute
      running(id, "Pasta", end)
      boot(end - 20 * hour)
      setClock(end + 5 * minute, id, alarmFirst)
      assertRings(id)
      assertTrue(told().isEmpty())
    }
  }

  @Test fun aheadItRunsOnAndRingsAtItsTime() = portal.use {
    for ((id, ahead) in listOf("c4000001" to 40 * 24 * hour, "c4000002" to 5 * minute)) {
      nowMs = end - 8 * minute
      val pasta = running(id, "Pasta", end)
      boot(end + ahead)
      deliver(id)
      assertRunsOn(pasta)
      setClock(end - 5 * minute)
      assertRunsOn(pasta)
      assertEquals(end, armedAt(id))
      nowMs = end
      deliver(id)
      assertRings(id)
    }
  }

  @Test fun aheadForLongerThanTheWaitItRunsAgainOnceTheClockIsSet() = portal.use {
    for ((id, ahead) in listOf("c5000001" to 40 * 24 * hour, "c5000002" to 3 * hour)) {
      nowMs = end - 8 * minute
      val pasta = running(id, "Pasta", end)
      boot(end + ahead)
      nobodySetsTheClock()
      assertEquals("as without the wait", SharedTimerState.DONE, state(id))
      setClock(end - 4 * minute)
      assertRunsOn(pasta)
      assertEquals(end, armedAt(id))
      nowMs = end
      deliver(id)
      assertRings(id)
    }
  }

  @Test fun whatAnotherRoomDidIsNotTurnedBack() = portal.use {
    val pasta = running("c6000001", "Pasta", end)
    boot(end + 3 * hour)
    nobodySetsTheClock()
    val paused = SharedTimerOps.pause(pasta, end - 5 * minute, "den-id")!!
    SharedTimers.commit(context, paused, SharedTimerWire.UPDATE, broadcast = false)
    setClock(end - 4 * minute)
    assertEquals(paused, timer(pasta.id))
    assertNull(armedAt(pasta.id))
  }

  /** Its ending there may be forgotten here by the time the clock is right: it was dated ahead. */
  @Test fun oneStoppedInAnotherRoomStaysStoppedOnceThatIsForgotten() = portal.use {
    val pasta = running("cc000001", "Pasta", end)
    boot(end + 3 * hour)
    nobodySetsTheClock()
    val stopped = SharedTimerOps.stop(SharedTimerOps.ring(pasta, nowMs, "den-id")!!, nowMs, "den-id")!!
    assertEquals(stopped, SharedTimers.commit(context, stopped, SharedTimerWire.UPDATE, broadcast = false))
    nowMs = end - 4 * minute
    running("cc000002", "Tea", end + hour)
    assertNull("forgotten", timer(pasta.id))
    setClock(end - 4 * minute)
    assertNull(timer(pasta.id))
    assertNull(armedAt(pasta.id))
  }

  /** The note of a timer that was really over, from before the last power cut. */
  @Test fun anOldNoteBringsNothingBackWhileTheClockIsBehind() = portal.use {
    for ((id, ok) in listOf("cd000001" to true, "cd000002" to false)) {
      nowMs = end - 8 * minute
      running(id, "Pasta", end)
      boot(end + 11 * minute, sinceBootMs = ClockTrust.WAIT_MS)
      assertQuietlyOver(id)
      if (ok) EndedTimers.seen(context, EndedTimers.known.value!!.timers, nowMs)
      boot(end - 20 * hour)
      nobodySetsTheClock()
      assertTrue(SharedTimers.snapshot(context).none { it.state.live })
      assertNull(armedAt(id))
      setClock(end + hour)
      assertTrue(SharedTimers.snapshot(context).none { it.state.live })
      assertEquals("a line that was put away stays away", if (ok) emptyList<String>() else listOf("Pasta"), told())
      device.prefs("immortal_ended_timers").edit().clear().commit()
    }
  }

  /** The app was started anew in between, for example by an update. */
  @Test fun aheadItRunsAgainAlsoAfterAnotherStartOfTheApp() = portal.use {
    val pasta = running("ce000001", "Pasta", end)
    boot(end + 3 * hour)
    nobodySetsTheClock()
    startApp()
    setClock(end - 4 * minute)
    assertRunsOn(pasta)
    assertEquals(end, armedAt(pasta.id))
  }

  @Test fun aRingGoesOnWhenTheClockIsSet() = portal.use {
    val pasta = running("c7000001", "Pasta", end)
    boot(end - 20 * hour)
    SharedTimers.commit(context, SharedTimerOps.ring(pasta, nowMs, "den-id")!!, SharedTimerWire.DONE, broadcast = false)
    setClock(end + 3 * hour)
    assertRings(pasta.id)
  }

  @Test fun withoutNetworkItIsDecidedAfterTwoMinutes() = portal.use {
    running("c8000001", "Tea", end)
    boot(end + 3 * minute)
    deliver("c8000001")
    assertEquals("not yet", SharedTimerState.RUNNING, state("c8000001"))
    nobodySetsTheClock()
    deliver("c8000001")
    assertRings("c8000001")

    nowMs = end - 8 * minute
    running("c8000002", "Pasta", end)
    boot(end + 11 * minute)
    nobodySetsTheClock()
    deliver("c8000002")
    assertQuietlyOver("c8000002")
  }

  /** Neither the two-minute alarm nor the handler came. */
  @Test fun anAlarmAfterTheWaitRingsThoughNothingEndedTheWait() = portal.use {
    running("cf000001", "Tea", end)
    running("cf000002", "Pasta", end - 7 * minute)
    boot(end - minute)
    device.elapsedMs = ClockTrust.WAIT_MS - 1
    nowMs = end
    deliver("cf000001")
    assertEquals("still waiting", SharedTimerState.RUNNING, state("cf000001"))

    boot(end - minute)
    device.elapsedMs = ClockTrust.WAIT_MS
    nowMs = end
    deliver("cf000001")
    assertRings("cf000001")
    assertEquals("the others are armed again", end - 7 * minute, armedAt("cf000002"))
  }

  @Test fun thePortalStaysAwakeUntilTheTimerIsArmed() = portal.use {
    val lock = Mockito.mock(PowerManager.WakeLock::class.java)
    val power = context.getSystemService(PowerManager::class.java)
    Mockito.doReturn(lock).`when`(power).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "immortal:clock-trust")
    val armed = mutableListOf<Long?>()
    Mockito.doAnswer { armed += armedAt("d0000001"); null }.`when`(lock).release()
    val work = mutableListOf<() -> Unit>()
    running("d0000001", "Pasta", end)
    boot(end + 3 * hour)
    EndedTimers.background = { work += it }

    setClock(end - 4 * minute)
    Mockito.verify(lock).acquire(Mockito.anyLong())
    assertTrue("held while it is decided", armed.isEmpty())
    work.toList().forEach { it() }
    assertEquals("let go once it is armed", listOf<Long?>(end), armed)
  }

  /** An update or a crash, long after the power came back. */
  @Test fun aLaterStartOfTheAppDecidesAtOnce() = portal.use {
    running("c9000001", "Pasta", end)
    boot(end + 3 * minute, sinceBootMs = ClockTrust.WAIT_MS)
    deliver("c9000001")
    assertRings("c9000001")
  }

  /** Android's boot message comes after the app's start, maybe before the late alarm. */
  @Test fun theBootMessageKeepsWhatTheStartKept() = portal.use {
    for ((id, late) in listOf("cb000001" to 5L, "cb000002" to 11L)) {
      nowMs = end - 8 * minute
      running(id, "Pasta", end)
      boot(end + late * minute, sinceBootMs = ClockTrust.WAIT_MS)
      TimerConfig.rearmAll(context)
      deliver(id)
      if (late == 5L) assertRings(id) else assertQuietlyOver(id)
    }
  }

  @Test fun theBootMessageWaitsForTheClockToo() = portal.use {
    val pasta = running("cb000003", "Pasta", end)
    boot(end + 3 * hour)
    TimerConfig.rearmAll(context)
    assertRunsOn(pasta)
    setClock(end - minute)
    assertEquals(end, armedAt(pasta.id))
  }

  @Test fun oneStartedWhileTheClockIsWrongRings() = portal.use {
    boot(end - 20 * hour)
    running("ca000001", "Tea", nowMs + minute / 2)
    running("ca000002", "Pasta", nowMs + 10 * minute)
    nowMs += minute / 2
    deliver("ca000001")
    assertRings("ca000001")
    setClock(end + 3 * hour)
    deliver("ca000002")
    assertRings("ca000002")
    assertTrue(told().isEmpty())
  }

  /** The alarms of timers from before the household had them, which the receiver rings by itself. */
  @Test fun aTimerOnlyKnownToItsAlarmIsNotRungHoursLate() = portal.use {
    boot(end - hour, sinceBootMs = 10 * minute)
    val old = TimerConfig.Timer("mw069oc0-102", "Old", 10 * minute, end)
    TimerConfig.arm(context, old, saved = true)
    nowMs = end + 3 * hour
    deliver(old.id)
    assertTrue(TimerConfig.load(context).isEmpty())
    assertNull(timer(old.id))
  }
}
