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

  private class Said(val type: String, val body: JSONObject)

  /** [older]: 1.392, from before [SharedTimer.settled] and `timer_over`; it sends no age. [ahead]: its clock is wrong. */
  private class Room(timer: SharedTimer, private val older: Boolean = false, private val ahead: Long = 0L) {
    var timers = listOf(if (older) timer.copy(settled = false) else timer)
    val timer get() = timers.single()

    fun tells(at: Long): List<Said> =
        (if (older) timers.filter { it.state.live } else SharedTimerMerge.toTell(timers, at + ahead)).map { said(it, at) }

    /** Its answer, if it has one. */
    fun hears(said: Said, at: Long): Said? {
      if (said.type == SharedTimerWire.OVER) {
        if (!older) timers = SharedTimerMerge.withoutMissedResume(timers, SharedTimerWire.decodeOver(said.body)!!)
        return null
      }
      val incoming = SharedTimerWire.decode(said.body, at + ahead)?.let { if (older) it.copy(settled = false) else it } ?: return null
      val result = SharedTimerMerge.merge(timers, incoming)
      timers = result.timers
      val ours = result.before?.takeIf { result.outcome == Outcome.STALE } ?: return null
      return when {
        !ours.settled -> said(ours, at)
        SharedTimerMerge.missedResume(incoming, ours.seq) -> Said(SharedTimerWire.OVER, SharedTimerWire.encodeOver(ours))
        else -> null
      }
    }

    private fun said(t: SharedTimer, at: Long) =
        Said(SharedTimerWire.UPDATE, SharedTimerWire.encode(t, at + ahead).apply { if (older) remove("age") })
  }

  /** Everyone tells the others what it has; answers go to everyone too, until nobody has any. */
  private fun meet(vararg rooms: Room, at: Long = back) {
    var said = rooms.flatMap { room -> room.tells(at).map { room to it } }
    var rounds = 0
    while (said.isNotEmpty()) {
      assertTrue("they never stop", rounds++ < 5)
      said = said.flatMap { (from, what) -> rooms.filter { it !== from }.mapNotNull { room -> room.hears(what, at)?.let { room to it } } }
    }
  }

  private fun <T> orders(items: List<T>): List<List<T>> =
      if (items.size < 2) listOf(items) else items.flatMap { first -> orders(items - first).map { listOf(first) + it } }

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

  /** Resumed one minute after the pause; the paused copy is from a room that missed it. */
  private val soon = SharedTimerOps.resume(paused, start + 6 * minute, "kitchen")!!
  private val soonRinging = SharedTimerOps.ring(soon, soon.endAtMs, "den")!!

  @Test fun aRoomThatMissedTheResumeForgetsItsPausedCopyOnceItRangOut() {
    val over = listOf("tv", "attic").map { SharedTimerOps.settle(soonRinging, soon.endAtMs + SharedTimer.RING_TIMEOUT_MS, it)!! }
    for (older in listOf(emptySet(), setOf(1), setOf(2), setOf(1, 2))) for (order in orders(listOf(0, 1, 2))) {
      val rooms = (listOf(paused) + over).mapIndexed { i, timer -> Room(timer, older = i in older) }
      meet(*order.map { rooms[it] }.toTypedArray())
      assertTrue("$older $order", rooms.none { room -> room.timers.any { it.state.live } })
    }
    val old = Room(paused, older = true)
    meet(old, Room(over[0]))
    assertEquals("1.392 doesn't know the message", paused, old.timer)
  }

  /** The tv was off when it ended and settled at once; it still rings in the den. */
  @Test fun aRingInAThirdRoomGoesOnAndReachesTheRoomThatWasPaused() {
    val now = soon.endAtMs + minute
    for (older in listOf(emptySet(), setOf(0), setOf(1), setOf(0, 1))) for (order in orders(listOf(0, 1, 2))) {
      val rooms = listOf(Room(paused, older = 0 in older), Room(soonRinging, older = 1 in older),
          Room(SharedTimerOps.settle(soon, now, "tv")!!))
      meet(*order.map { rooms[it] }.toTypedArray(), at = now)
      for (i in 0..1) assertEquals("$older $order $i", SharedTimerState.RINGING, rooms[i].timer.state)
    }
  }

  @Test fun aTimerThatRunsSurvivesARoomWhoseClockIsAheadAndRingsEverywhereElse() {
    val now = start + 8 * minute
    val ahead = 20 * minute
    for (older in listOf(emptySet(), setOf(0), setOf(1), setOf(0, 1))) for (order in orders(listOf(0, 1, 2))) {
      val rooms = listOf(Room(paused, older = 0 in older), Room(soon, older = 1 in older),
          Room(SharedTimerOps.settle(soon, now + ahead, "tv")!!, ahead = ahead))
      meet(*order.map { rooms[it] }.toTypedArray(), at = now)
      for (i in 0..1) {
        assertEquals("$older $order $i", SharedTimerState.RUNNING, rooms[i].timer.state)
        assertEquals("$older $order $i", soon.remaining(now), rooms[i].timer.remaining(now))
      }
      rooms[1].timers = listOf(soonRinging)
      meet(*order.map { rooms[it] }.toTypedArray(), at = soon.endAtMs)
      for (i in 0..1) assertEquals("$older $order $i", SharedTimerState.RINGING, rooms[i].timer.state)
    }
  }

  /** The den was out of reach while the kitchen heard the tv, and comes back later. */
  @Test fun aForgottenPausedTimerStillRingsWhenTheRoomItRunsInIsHeardAgain() {
    val now = start + 8 * minute
    for (den in listOf(soon, soonRinging)) for (older in listOf(false, true)) {
      val kitchen = Room(paused)
      val tv = Room(SharedTimerOps.settle(soon, now, "tv")!!)
      meet(kitchen, tv, at = now)
      assertTrue(kitchen.timers.isEmpty())
      meet(Room(den, older), kitchen, tv, at = if (den === soon) now else soon.endAtMs)
      assertEquals(den.state, kitchen.timer.state)
    }
  }

  @Test fun onlyAPauseOlderThanWhatEndedIsForgotten() {
    val over = SharedTimerWire.Over(paused.id, paused.seq + 3)
    assertTrue(SharedTimerMerge.withoutMissedResume(listOf(paused), over).isEmpty())
    val closer = listOf(over.copy(seq = paused.seq + 2), over.copy(id = "bbbbbbbb"))
    for (other in closer) assertEquals(listOf(paused), SharedTimerMerge.withoutMissedResume(listOf(paused), other))
    for (kept in listOf(pasta, ringing, soon, rungOut)) {
      assertEquals(listOf(kept), SharedTimerMerge.withoutMissedResume(listOf(kept), over.copy(seq = 99)))
    }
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
