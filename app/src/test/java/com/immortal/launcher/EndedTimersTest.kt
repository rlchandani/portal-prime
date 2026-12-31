/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito

/** Timers that ended while this Portal was off, through its real start rules, store and merge. */
class EndedTimersTest {
  private val minute = 60_000L
  private val hour = 60 * minute
  private val self = "kitchen-id"
  /** A plain afternoon, UTC. */
  private val ended = java.time.Instant.parse("2027-03-05T18:12:00Z").toEpochMilli()
  private val now = ended + 15 * minute
  private val prefs = ScreensaverTestPrefs()
  private val context: Context = Mockito.mock(Context::class.java)
  private var timers = listOf<SharedTimer>()

  @Before fun open() {
    Mockito.`when`(context.getSharedPreferences("immortal_ended_timers", Context.MODE_PRIVATE)).thenReturn(prefs)
  }

  private fun timer(id: String, name: String, endAt: Long = ended) =
      SharedTimerOps.create(id, name, "Kitchen", self, 10 * minute, endAt - 10 * minute, self)!!

  private val pasta = timer("aaaaaaaa", "Pasta")

  /** The app starts at [at]; the alarms of [armed] are still there. */
  private fun start(at: Long = now, armed: List<SharedTimer> = emptyList()) {
    val alarms = armed.map { TimerConfig.Timer(it.id, it.name, it.durationMs, it.endAtMs) }
    val plan = SharedTimerStartup.plan(timers, alarms, at, self, "Kitchen")
    timers = plan.timers
    EndedTimers.started(context, plan.ended, self, elapsedMs = 5_000L)
  }

  private fun shown(at: Long = now) = EndedTimers.shown(EndedTimers.known.value!!.timers, timers, at)
  private fun names(at: Long = now) = shown(at).map { it.name }
  private fun text(guests: Boolean = false, use24: Boolean = false) =
      EndedTimers.text(shown(), guests, use24, TimeZone.getTimeZone("UTC"), Locale.US)
  private fun hears(change: SharedTimer) { timers = SharedTimerMerge.merge(timers, change).timers }

  @Test fun oneSaysItsNameAndTime() {
    timers = listOf(pasta); start()
    assertEquals("Pasta ended at 6:12 PM while this Portal was off", text())
    assertEquals("Pasta ended at 18:12 while this Portal was off", text(use24 = true))
    assertEquals("A timer ended at 6:12 PM while this Portal was off", text(guests = true))
  }

  @Test fun oneWithoutANameIsATimer() {
    timers = listOf(timer("aaaaaaaa", SharedTimer.DEFAULT_NAME)); start()
    assertEquals("A timer ended at 6:12 PM while this Portal was off", text())
  }

  @Test fun severalAreCounted() {
    timers = listOf(pasta, timer("bbbbbbbb", "Tea"), timer("cccccccc", "Pie", ended - hour)); start()
    assertEquals("3 timers ended while this Portal was off", text())
    assertEquals("3 timers ended while this Portal was off", text(guests = true))
  }

  @Test fun onlyRunningTimersWhoseTimeHasPassedEnded() {
    val paused = SharedTimerOps.pause(timer("bbbbbbbb", "Tea"), ended - minute, self)!!
    val rang = SharedTimerOps.ring(timer("cccccccc", "Pie"), ended, self)!!
    timers = listOf(paused, rang, timer("dddddddd", "Bread", now + minute)); start()
    assertTrue(names().isEmpty())
    assertTrue("not later either", names(now + hour).isEmpty())
  }

  @Test fun whatSomebodyDidWithItElsewhereTakesTheLineAwayWheneverItIsHeard() {
    val ringing = SharedTimerOps.ring(pasta, ended, "den")!!
    val paused = SharedTimerOps.pause(pasta, ended - minute, "den")!!
    for (change in listOf(SharedTimerOps.stop(ringing, ended + minute, "den")!!, paused, SharedTimerOps.resume(paused, now, "den")!!,
        SharedTimerOps.addMinute(ringing, now, "den")!!.let { SharedTimerOps.addMinute(it, now, "den")!! })) {
      timers = listOf(pasta); start()
      assertEquals(listOf("Pasta"), names())
      hears(change)
      assertTrue(change.toString(), names().isEmpty())
    }
  }

  /** Its alarm was still there and may ring late; boot may also drop it, and then nobody was told. */
  @Test fun oneStillArmedIsToldOnlyIfItDoesNotRing() {
    timers = listOf(pasta); start(ended + 3 * minute, armed = listOf(pasta))
    assertEquals(listOf(pasta), timers)
    assertEquals(listOf("Pasta"), names())
    timers = listOf(SharedTimerOps.ring(pasta, now, self)!!)
    assertTrue(names().isEmpty())
  }

  /** Rang, went on for a minute, rang out: that end was here, not while it was off. */
  @Test fun aLaterEndOfTheSameTimerIsNotTheOldOne() {
    timers = listOf(pasta); start(ended + 3 * minute, armed = listOf(pasta))
    val more = SharedTimerOps.addMinute(SharedTimerOps.ring(pasta, now, self)!!, now, self)!!
    timers = listOf(SharedTimerOps.settle(more, now + 20 * minute, self)!!)
    assertTrue(names(now + 20 * minute).isEmpty())
  }

  @Test fun oldNewsIsNotTold() {
    timers = listOf(pasta); start(ended + 13 * hour)
    assertTrue(names(ended + 13 * hour).isEmpty())
    assertEquals(listOf("Pasta"), names(ended + EndedTimers.SHOWN_MS - 1))
    assertTrue(names(ended + EndedTimers.SHOWN_MS).isEmpty())
  }

  @Test fun itOutlivesASecondRestartAndOkEndsItForGood() {
    for (armed in listOf(emptyList(), listOf(pasta))) {
      timers = listOf(pasta); start(armed = armed)
      start()
      assertEquals(listOf("Pasta"), names())
      EndedTimers.seen(context, shown(), now)
      assertTrue(names().isEmpty())
      start(now + minute)
      assertTrue("after another restart", names(now + minute).isEmpty())
      prefs.edit().clear().commit()
    }
  }

  @Test fun okOnOneLeavesWhatCameAfterIt() {
    timers = listOf(pasta); start()
    val read = shown()
    timers = timers + timer("bbbbbbbb", "Tea"); start()
    EndedTimers.seen(context, read, now)
    assertEquals(listOf("Tea"), names())
  }

  @Test fun aClockBehindAtTheStartIsMadeUpForOnceItIsSet() {
    timers = listOf(pasta); start(ended - 20 * hour)
    assertTrue(names().isEmpty())
    EndedTimers.clockSet(context, SharedTimerStartup.due(timers, now), self, emptySet(), elapsedMs = 60_000L)
    assertEquals(listOf("Pasta"), names())
    assertEquals("the others get their time again", EndedTimers.WAIT_MS, EndedTimers.waitMs(EndedTimers.known.value!!, 60_000L))
  }

  @Test fun aClockAheadAtTheStartHidesNothingAndMakesNothingUp() {
    val bread = timer("bbbbbbbb", "Bread", now + 5 * minute)
    timers = listOf(pasta, bread); start(now + 40 * 24 * hour)
    assertTrue(names(now + 40 * 24 * hour).isEmpty())
    EndedTimers.clockSet(context, SharedTimerStartup.due(timers, now), self, back = setOf(bread.id), elapsedMs = 60_000L)
    timers = SharedTimerMerge.prune(timers, now)
    assertEquals(listOf("Pasta"), names())
    assertEquals("its time was still to come", listOf("Pasta"), names(now + 10 * minute))
  }

  @Test fun homeWaitsTwoMinutesForTheOthers() {
    val known = EndedTimers.Known(emptyList(), 5_000L)
    assertEquals(EndedTimers.WAIT_MS, EndedTimers.waitMs(known, 5_000L))
    assertEquals(minute, EndedTimers.waitMs(known, 5_000L + minute))
    assertEquals(0L, EndedTimers.waitMs(known, 5_000L + hour))
  }

  @Test fun theTimersThemselvesStayAsTheStartLeavesThem() {
    timers = listOf(pasta); start()
    val settled = timers.single()
    assertTrue(settled.settled && settled.state == SharedTimerState.DONE)
    EndedTimers.seen(context, shown(), now)
    assertEquals(listOf(settled), timers)
    assertTrue("nothing to send", SharedTimerMerge.toTell(timers, now).isEmpty())
  }
}
