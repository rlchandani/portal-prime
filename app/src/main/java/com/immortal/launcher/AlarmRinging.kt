/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The alarm ringing right now, if any, and the two ways to end it: [snooze] and [dismiss]. The ringing screen's
 * buttons and Jarvis ("snooze", "stop the alarm") both go through here, so a spoken snooze also closes the screen
 * (it watches [ringing]). A ring counts as over once [AlarmSound]'s auto-silence has passed.
 */
internal object AlarmRinging {
  /** [id] is the alarm's slot ([MoreAlarms.MAIN_ID] for the main alarm); [sinceMs] is on [MonotonicMs]'s clock. */
  data class Ring(val id: Int, val label: String, val sinceMs: Long)

  /** Longer than the sound, so the screen is never given away while an alarm still rings. */
  const val RING_MS = AlarmSound.AUTO_SILENCE_MS + 5_000L
  const val EXTRA_ID = "alarm_id"
  private val state = MutableStateFlow<Ring?>(null)
  val ringing: StateFlow<Ring?> = state.asStateFlow()

  /** The ring still under way at [now]; null once it auto-silenced. Pure. */
  fun active(ring: Ring?, now: Long): Ring? = ring?.takeIf { now - it.sinceMs in 0..RING_MS }

  fun current(now: Long = MonotonicMs.now()): Ring? = active(state.value, now)

  fun started(id: Int, label: String, now: Long = MonotonicMs.now()): Ring =
      Ring(id, label, now).also { state.value = it }

  /**
   * [AlarmSound] ran its full time and nobody answered: the ring ends (its screen closes with it) and is shown as
   * missed. A newer ring that took over meanwhile is left alone.
   */
  fun unanswered(context: Context, ring: Ring) {
    if (!state.compareAndSet(ring, null)) return
    AlarmReceiver.clearNotification(context)
    val ledger = AlarmLedgerStore.edit(context) { it.ringUnanswered(ring.id, ring.label, AlarmLedgerStore.now(context)) }
    MissedAlarms.notify(context, ledger)
    ScreenOwner.ownerEnded(context)
    SleepScheduler.onWakingEnded(context, attended = false)
  }

  /** Forgets the ring without touching sound or screen (tests share this process-wide state). */
  internal fun dismissForTest() { state.value = null }

  /**
   * Stops the ring and rings again in [minutes]; null when nothing was ringing. The ringing screen passes its own
   * alarm as [fallback] so its button always works, even for a ring this process no longer remembers.
   */
  fun snooze(context: Context, minutes: Int = AlarmSnooze.MINUTES, fallback: Ring? = null,
      now: Long = MonotonicMs.now()): Ring? {
    val ring = take(now) ?: fallback ?: return null
    silence(context)
    AlarmScheduler.snooze(context.applicationContext, ring.id, ring.label, minutes)
    ScreenOwner.ownerEnded(context)
    SleepScheduler.onWakingEnded(context, attended = true)
    return ring
  }

  /**
   * Stops the ring for good (the next occurrence stays armed); null when nothing was ringing. The ringing screen
   * passes [force] so Dismiss always silences it.
   */
  fun dismiss(context: Context, force: Boolean = false, now: Long = MonotonicMs.now()): Ring? {
    val ring = take(now)
    if (ring == null && !force) return null
    silence(context)
    WakeLightState.noteAttended()
    AlarmLedgerStore.edit(context) { it.ringAnswered() }
    ScreenOwner.ownerEnded(context)
    SleepScheduler.onWakingEnded(context, attended = true)
    BriefingLauncher.afterWake(context)
    return ring
  }

  private fun silence(context: Context) {
    AlarmSound.stop(context)
    AlarmReceiver.clearNotification(context)
  }

  /** Clears the ring, returning it only if it was still under way (a stale one is just forgotten). */
  private fun take(now: Long): Ring? {
    while (true) {
      val ring = state.value
      if (state.compareAndSet(ring, null)) return active(ring, now)
    }
  }
}
