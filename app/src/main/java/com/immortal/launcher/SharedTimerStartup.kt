/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log

/**
 * What the app does with saved timers when its process starts (after a restart, an update or a
 * reboot). [plan] is pure; [reconcile] applies it.
 * - Running timers keep counting from their saved deadline. One with no alarm left in the
 *   [TimerConfig] ledger is re-armed, or — when its time already passed (the boot cleanup dropped
 *   it) — quietly marked done instead of ringing late. Home tells of it ([EndedTimers]).
 * - A ringing timer shows its card again (silently) until its ring times out.
 * - While the clock may still be wrong ([ClockTrust]) no running timer ends; [decideAgain] makes up for that.
 * - Kitchen timers started before shared timers existed join the household under their own id.
 */
internal object SharedTimerStartup {
  data class Plan(
      val timers: List<SharedTimer>,
      val arm: List<SharedTimer>,
      val reshow: List<SharedTimer>,
      val adopted: List<SharedTimer>,
      /** [due] at this start. */
      val ended: List<SharedTimer>,
  )

  /** Timers whose time has passed though they still count as running: it came while nobody was there to ring them. */
  fun due(timers: List<SharedTimer>, nowMs: Long): List<SharedTimer> =
      timers.filter { it.state == SharedTimerState.RUNNING && it.endAtMs <= nowMs }

  fun plan(saved: List<SharedTimer>, ledger: List<TimerConfig.Timer>, nowMs: Long, self: String, room: String,
      trusted: Boolean = true): Plan {
    val armed = ledger.map { it.id }.toSet()
    val kept = SharedTimerMerge.prune(saved, nowMs).map { t ->
      when {
        trusted && t.state == SharedTimerState.RUNNING && t.id !in armed && t.endAtMs <= nowMs ->
          SharedTimerOps.settle(t, nowMs, self) ?: t
        t.state == SharedTimerState.RINGING && nowMs - t.changedAtMs >= SharedTimer.RING_TIMEOUT_MS ->
          SharedTimerOps.settle(t, nowMs, self) ?: t
        else -> t
      }
    }
    val known = kept.map { it.id }.toSet()
    val adopted = ledger.filter { it.id !in known && it.endAtMillis > nowMs && SharedTimerWire.isId(it.id) }
        .mapNotNull { legacy ->
          SharedTimerOps.create(legacy.id, legacy.label, room, self, legacy.durationMs.coerceAtLeast(legacy.endAtMillis - nowMs),
              nowMs, self)?.copy(endAtMs = legacy.endAtMillis)
        }
    val all = kept + adopted
    return Plan(
        timers = all,
        arm = kept.filter { it.state == SharedTimerState.RUNNING && it.id !in armed && it.endAtMs > nowMs },
        reshow = all.filter { it.state == SharedTimerState.RINGING },
        adopted = adopted,
        ended = if (trusted) due(saved, nowMs) else emptyList(),
    )
  }

  /**
   * The clock is right now: what [saved] running timers become. One that ended longer ago than a ring lasts is over;
   * the others are armed, also one due a moment ago (its alarm may be on its way to ring this very moment). [startedHere]
   * are left to their alarms, and a ring goes on.
   */
  fun planAgain(saved: List<SharedTimer>, ledger: List<TimerConfig.Timer>, nowMs: Long, self: String,
      startedHere: (String) -> Boolean): Plan {
    val armed = ledger.map { it.id }.toSet()
    fun idle(t: SharedTimer) = t.state == SharedTimerState.RUNNING && t.id !in armed && !startedHere(t.id)
    val kept = SharedTimerMerge.prune(saved, nowMs).map { t ->
      if (idle(t) && t.endAtMs <= nowMs - SharedTimer.RING_TIMEOUT_MS) SharedTimerOps.settle(t, nowMs, self) ?: t else t
    }
    return Plan(kept, arm = kept.filter(::idle), reshow = emptyList(), adopted = emptyList(),
        ended = due(saved, nowMs).filterNot { startedHere(it.id) })
  }

  /**
   * The clock was set, or is taken as right: running timers are looked at once more. One that was ended here by a clock
   * ahead of the time runs again, if the clock was set back since. Nothing is sent. Call off the main thread.
   */
  @Synchronized fun decideAgain(context: Context) {
    val now = SharedTimers.clock()
    TimerConfig.rearmAll(context, nowMillis = now, trusted = true)
    val self = SharedTimers.selfId(context) ?: return
    val ended = EndedTimers.saved(context)
    val at = EndedTimers.powerOn(context)
    var back = emptySet<String>()
    val plan = SharedTimers.restore(context) { saved ->
      val early = EndedTimers.endedTooEarly(ended, saved, now, at)
      back = early.map { it.id }.toSet()
      planAgain(saved.filterNot { it.id in back } + early, TimerConfig.load(context), now, self, TimerConfig::startedHere)
    }
    arm(context, plan)
    EndedTimers.clockSet(context, plan.ended, self, back)
  }

  private fun arm(context: Context, plan: Plan) = plan.arm.forEach {
    TimerConfig.arm(context, TimerConfig.Timer(it.id, it.name, it.durationMs, it.endAtMs), saved = true)
  }

  fun reconcile(context: Context) {
    val self = SharedTimers.selfId(context) ?: return
    val now = SharedTimers.clock()
    val trusted = !ClockTrust.waiting
    val room = SharedTimers.selfName(context)
    val plan = SharedTimers.restore(context) { saved -> SharedTimerStartup.plan(saved, TimerConfig.load(context), now, self, room, trusted) }
    // Off the main thread: it reads and writes a file.
    if (trusted) EndedTimers.background {
      runCatching { EndedTimers.started(context, plan.ended, self) }
          .onFailure { Log.w("HearthpaneTimers", "ended timers not noted", it) }
    }
    arm(context, plan)
    plan.reshow.forEach { SharedTimerPresenter.reshow(context, it) }
    plan.adopted.forEach { HouseholdBus.send(context, SharedTimerWire.SET, SharedTimerWire.encode(it, now)) }
  }
}
