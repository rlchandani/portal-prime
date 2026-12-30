/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.SharedTimerMerge.Outcome
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rooms that were apart while a timer ended in one of them, over the real messages and merge. A room answers a stale
 * message with its own copy, as [SharedTimers] does.
 */
class SharedTimerOutageTest {
  private val minute = 60_000L
  private val start = 5_000_000L
  private val pasta = SharedTimerOps.create("aaaaaaaa", "Pasta", "Kitchen", "kitchen", 10 * minute, start, "kitchen")!!
  private val back = start + 40 * minute

  /** [older]: a version from before [SharedTimer.settled]; it sends no age and marks nothing. */
  private class Room(timer: SharedTimer, private val older: Boolean = false) {
    var timers = listOf(if (older) timer.copy(settled = false) else timer)
    val timer get() = timers.single()

    fun tells(at: Long): List<JSONObject> =
        (if (older) timers.filter { it.state.live } else SharedTimerMerge.toTell(timers, at)).map { body(it, at) }

    /** Its answer, if it has one. */
    fun hears(body: JSONObject, at: Long): JSONObject? {
      val incoming = SharedTimerWire.decode(body, at)?.let { if (older) it.copy(settled = false) else it } ?: return null
      val result = SharedTimerMerge.merge(timers, incoming)
      timers = result.timers
      return result.before?.takeIf { result.outcome == Outcome.STALE && SharedTimerMerge.answers(it, incoming) }?.let { body(it, at) }
    }

    private fun body(t: SharedTimer, at: Long) = SharedTimerWire.encode(t, at).apply { if (older) remove("age") }
  }

  /** Everyone tells the others what it has; answers go to everyone too, until nobody has any. */
  private fun meet(vararg rooms: Room) {
    var said = rooms.flatMap { room -> room.tells(back).map { room to it } }
    var rounds = 0
    while (said.isNotEmpty()) {
      assertTrue("they never stop", rounds++ < 5)
      said = said.flatMap { (from, body) -> rooms.filter { it !== from }.mapNotNull { room -> room.hears(body, back)?.let { room to it } } }
    }
  }

  private val ringing = SharedTimerOps.ring(pasta, pasta.endAtMs, "tv")!!
  private val rungOut = SharedTimerOps.settle(ringing, pasta.endAtMs + SharedTimer.RING_TIMEOUT_MS, "tv")!!
  private val missedWhileOff = SharedTimerOps.settle(pasta, start + 30 * minute, "tv")!!
  private val paused = SharedTimerOps.pause(pasta, start + 5 * minute, "kitchen")!!
  private val resumed = SharedTimerOps.resume(paused, start + 38 * minute, "kitchen")!!

  @Test fun aTimerPausedElsewhereOutlivesAnEndingNobodyMade() {
    for (settled in listOf(rungOut, missedWhileOff)) for (kept in listOf(paused, resumed)) {
      assertEquals(pasta.seq + 2, settled.seq)
      for (order in listOf(true, false)) {
        val kitchen = Room(kept)
        val tv = Room(settled)
        if (order) meet(kitchen, tv) else meet(tv, kitchen)
        listOf(kitchen, tv).forEach {
          assertEquals(kept.state, it.timer.state)
          assertEquals(kept.remaining(back), it.timer.remaining(back))
        }
      }
    }
  }

  @Test fun itAlsoOutlivesOneFromAnOlderPortal() {
    for (kept in listOf(paused, resumed)) {
      val kitchen = Room(kept)
      val den = Room(missedWhileOff)
      val old = Room(rungOut.copy(by = "zz"), older = true)
      meet(old, den, kitchen)
      assertEquals(listOf(kept.state, kept.state), listOf(kitchen.timer.state, den.timer.state))
      // The older one follows again with the next changes.
      val next = SharedTimerOps.addMinute(SharedTimerOps.addMinute(kitchen.timer, back, "kitchen")!!, back, "kitchen")!!
      kitchen.timers = listOf(next)
      meet(kitchen, den, old)
      assertEquals(listOf(kept.state, kept.state, kept.state), listOf(kitchen, den, old).map { it.timer.state })
    }
  }

  @Test fun aRoomThatMissedTheResumeLearnsThatItRangOut() {
    val soon = SharedTimerOps.resume(paused, start + 6 * minute, "kitchen")!!
    val rang = SharedTimerOps.ring(soon, soon.endAtMs, "tv")!!
    val over = listOf("tv", "attic").map { SharedTimerOps.settle(rang, soon.endAtMs + SharedTimer.RING_TIMEOUT_MS, it)!! }
    for (older in listOf(emptySet(), setOf(0), setOf(1), setOf(2), setOf(1, 2))) for (reversed in listOf(false, true)) {
      val rooms = (listOf(paused) + over).mapIndexed { i, timer -> Room(timer, older = i in older) }
      meet(*(if (reversed) rooms.reversed() else rooms).toTypedArray())
      assertEquals("$older", List(3) { SharedTimerState.DONE }, rooms.map { it.timer.state })
      if (older.isEmpty()) assertTrue("nobody stopped it", rooms.all { it.timer.settled })
    }
  }

  @Test fun aSettledEndIsNoAnswerToATimerThatRunsOrRings() {
    assertTrue(SharedTimerMerge.answers(rungOut, paused))
    for (live in listOf(pasta, resumed, ringing)) assertEquals(false, SharedTimerMerge.answers(rungOut, live))
    assertTrue(SharedTimerMerge.answers(rungOut.copy(settled = false), pasta))
  }

  @Test fun whatSomebodyStoppedOrCancelledStaysOver() {
    val stopped = SharedTimerOps.stop(ringing, pasta.endAtMs + minute, "den")!!
    val cancelled = SharedTimerOps.cancel(pasta, start + 6 * minute, "den")!!
    for (ended in listOf(stopped, cancelled)) for (kept in listOf(pasta, paused)) {
      val rooms = arrayOf(Room(kept), Room(ended), Room(rungOut))
      meet(*rooms)
      assertTrue(rooms.map { it.timer.state }.toString(), rooms.none { it.timer.state.live })
    }
  }

  @Test fun aTimerThatIsReallyOverDoesNotComeBack() {
    // One minute more after the first ring, then it rang out: every earlier copy is too old.
    val more = SharedTimerOps.addMinute(ringing, pasta.endAtMs + minute, "tv")!!
    val over = SharedTimerOps.settle(SharedTimerOps.ring(more, more.endAtMs, "tv")!!, back, "tv")!!
    for (copy in listOf(pasta, paused, ringing, more, SharedTimerOps.ring(more, more.endAtMs, "den")!!)) {
      assertEquals(copy.toString(), over, SharedTimerMerge.merge(listOf(over), copy).timers.single())
    }
  }

  @Test fun somebodysStopCountsMoreThanASettledEnd() {
    val stopped = SharedTimerOps.stop(ringing, back, "aa")!!
    assertEquals(stopped, SharedTimerMerge.merge(listOf(rungOut), stopped).timers.single())
    assertEquals(stopped, SharedTimerMerge.merge(listOf(stopped), rungOut).timers.single())
  }

  @Test fun aSettledEndIsNotTold() {
    assertTrue(SharedTimerMerge.toTell(listOf(rungOut), back).isEmpty())
    assertEquals(1, SharedTimerMerge.toTell(listOf(rungOut.copy(settled = false)), back).size)
  }
}
