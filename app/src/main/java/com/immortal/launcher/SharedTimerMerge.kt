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
 * re-anchor a running countdown.
 */
internal object SharedTimerMerge {
  enum class Outcome { APPLIED, DUPLICATE, STALE, REJECTED }

  data class Result(val timers: List<SharedTimer>, val outcome: Outcome, val before: SharedTimer?, val after: SharedTimer?)

  private val order = compareBy<SharedTimer>({ it.seq }, { it.state.rank }, { it.by })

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
   * one that is due this moment or has rung out: each room settles those by itself.
   */
  fun toTell(timers: List<SharedTimer>, nowMs: Long): List<SharedTimer> = prune(timers, nowMs).filterNot {
    it.state == SharedTimerState.RUNNING && it.remaining(nowMs) == 0L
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
