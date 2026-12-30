/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Household convergence rules for [SharedTimer]s, pure so every device (and the tests) agree.
 * Last writer wins by ([SharedTimer.seq], state rank, [SharedTimer.by]); an identical version is a
 * duplicate (a repeat datagram or a second relay) and changes nothing — in particular it does not
 * re-anchor a running countdown. A [SharedTimer.settled] ending is the exception: it loses to a change made without
 * knowing of it.
 */
internal object SharedTimerMerge {
  enum class Outcome { APPLIED, DUPLICATE, STALE, REJECTED }

  data class Result(val timers: List<SharedTimer>, val outcome: Outcome, val before: SharedTimer?, val after: SharedTimer?)

  private val order = compareBy<SharedTimer>({ it.seq }, { it.state.rank }, { !it.settled }, { it.by })

  /** Positive when [a] should replace [b]. */
  fun compare(a: SharedTimer, b: SharedTimer): Int = order.compare(a, b)

  /** Folds [incoming] into [timers]; a new live timer past [SharedTimer.MAX_LIVE] is refused. */
  fun merge(timers: List<SharedTimer>, incoming: SharedTimer): Result {
    val local = timers.firstOrNull { it.id == incoming.id }
    if (local == null) {
      if (incoming.state.live && timers.count { it.state.live } >= SharedTimer.MAX_LIVE) {
        return Result(timers, Outcome.REJECTED, null, null)
      }
      return Result(timers + incoming, Outcome.APPLIED, null, incoming)
    }
    val c = compare(incoming, local)
    return when {
      givesWay(local, incoming) -> Result(timers.map { if (it.id == incoming.id) incoming else it }, Outcome.APPLIED, local, incoming)
      // No answer: the sender would only repeat itself.
      givesWay(incoming, local) -> Result(timers, Outcome.DUPLICATE, local, local)
      c > 0 -> {
        // The same ring, heard from another room: it goes on from when it began here, or it would never time out.
        val sameRing = local.seq == incoming.seq && local.state == SharedTimerState.RINGING && incoming.state == SharedTimerState.RINGING
        val next = if (sameRing) incoming.copy(changedAtMs = minOf(local.changedAtMs, incoming.changedAtMs)) else incoming
        Result(timers.map { if (it.id == next.id) next else it }, Outcome.APPLIED, local, next)
      }
      c == 0 -> Result(timers, Outcome.DUPLICATE, local, local)
      else -> Result(timers, Outcome.STALE, local, local)
    }
  }

  /**
   * Whether [ending], settled by a device alone, stands for less than [change]. It took two steps, the ring and its
   * end, from the timer both rooms knew; a pause since then is one step from there and a resume two. The copies from
   * before are further behind, so a timer that is really over doesn't come back.
   */
  private fun givesWay(ending: SharedTimer, change: SharedTimer): Boolean = ending.settled && change.seq >= ending.seq - 1 &&
      (change.state == SharedTimerState.PAUSED || change.state == SharedTimerState.RUNNING)

  /**
   * Whether [copy] is still paused from before a resume its room missed, given that the timer settled as [endingSeq]:
   * that ending took two steps from a copy which must itself be newer than the pause.
   */
  fun missedResume(copy: SharedTimer, endingSeq: Long): Boolean =
      copy.state == SharedTimerState.PAUSED && copy.seq <= endingSeq - 3

  /**
   * [timers] without the paused copy that [over] is about. It is forgotten, not ended: the room that said so may have
   * been off or have a wrong clock, and a timer that still runs or rings elsewhere must be able to come in and ring.
   */
  fun withoutMissedResume(timers: List<SharedTimer>, over: SharedTimerWire.Over): List<SharedTimer> =
      timers.filterNot { it.id == over.id && missedResume(it, over.seq) }

  /**
   * Drops tombstones older than [SharedTimer.TOMBSTONE_MS] (and any from a clock jump backwards), and the oldest past
   * [SharedTimer.MAX_TOMBSTONES].
   */
  fun prune(timers: List<SharedTimer>, nowMs: Long): List<SharedTimer> {
    val remembered = endedWithin(timers, nowMs, SharedTimer.TOMBSTONE_MS).take(SharedTimer.MAX_TOMBSTONES).map { it.id }.toSet()
    return timers.filter { it.state.live || it.id in remembered }
  }

  /** Stopped and cancelled ones no older than [maxAgeMs], newest first. */
  fun endedWithin(timers: List<SharedTimer>, nowMs: Long, maxAgeMs: Long): List<SharedTimer> =
      timers.filter { !it.state.live && nowMs - it.changedAtMs in 0L..maxAgeMs }.sortedByDescending { it.changedAtMs }

  /**
   * What another Portal should hear when one of the two was away: live timers, and the endings it may have missed. Not
   * one that is due this moment, has rung out or was settled here: each room does that by itself.
   */
  fun toTell(timers: List<SharedTimer>, nowMs: Long): List<SharedTimer> = prune(timers, nowMs).filterNot {
    it.settled || it.state == SharedTimerState.RUNNING && it.remaining(nowMs) == 0L
  } - unanswered(timers, nowMs).toSet()

  /** Ringing timers nobody stopped within [SharedTimer.RING_TIMEOUT_MS]. */
  fun unanswered(timers: List<SharedTimer>, nowMs: Long): List<SharedTimer> = timers.filter {
    it.state == SharedTimerState.RINGING && nowMs - it.changedAtMs >= SharedTimer.RING_TIMEOUT_MS
  }

  /** The order timers are listed in everywhere: ringing first, then soonest to end, paused last. */
  fun display(timers: List<SharedTimer>, nowMs: Long): List<SharedTimer> = timers.filter { it.state.live }
      .sortedWith(compareBy<SharedTimer>({ displayGroup(it) }, { it.remaining(nowMs) }, { it.id }))

  private fun displayGroup(t: SharedTimer): Int = when (t.state) {
    SharedTimerState.RINGING -> 0
    SharedTimerState.RUNNING -> 1
    else -> 2
  }
}
