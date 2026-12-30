/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The sunrise light under way, if any. Set by [SunriseReceiver] before the light opens (so an ending dream already
 * sees it) and cleared by [WakeLightActivity]. It runs out by itself, so a light that never opened can't keep the
 * photo frame away.
 */
internal object WakeLightState {
  /** [sinceMs] is on [MonotonicMs]'s clock, so a recreated screen carries on where the ramp was. */
  data class Light(val rampMinutes: Int, val chime: Boolean, val sinceMs: Long)

  /** How long the light stays at full brightness when nobody turns it off. */
  const val HOLD_MINUTES = 30

  /** The sunrise light's place in the [AlarmLedger]; no alarm slot uses it. */
  const val LEDGER_ID = -1
  const val LABEL = "Sunrise alarm"
  /** The chime plays as the light nears full, once however often the screen is rebuilt. */
  private const val CHIME_AT = 0.85f
  /** A light that joins its ramp with less than this left before the chime does without it. */
  private const val CHIME_AFTER_JOINING_MS = 60_000L

  private const val SILENT_CHIME_PERCENT = 30

  /** The closing chime's volume: the household's chime volume, or a soft one when that is 0%. */
  fun chimeVolume(percent: Int): Float =
      (if (percent <= 0) SILENT_CHIME_PERCENT else percent).coerceAtMost(100) / 100f

  @Volatile private var light: Light? = null
  private var chimed = false
  /** Somebody turned off an alarm while the light was on: they are up, so the light was not missed. */
  @Volatile var attended = false
    private set

  fun totalMs(light: Light): Long = (light.rampMinutes + HOLD_MINUTES) * 60_000L

  fun active(light: Light?, now: Long): Light? = light?.takeIf { now - it.sinceMs in 0 until totalMs(it) }

  fun current(now: Long = MonotonicMs.now()): Light? = active(light, now)

  /** [now]: when the ramp begins. [joinedMs]: when the light really comes on, later if it waited for a call. */
  fun started(rampMinutes: Int, chime: Boolean, now: Long = MonotonicMs.now(), joinedMs: Long = now): Light =
      Light(rampMinutes.coerceIn(1, 60), chime, now).also {
        light = it
        chimed = joinedMs > now && progress(it, joinedMs + CHIME_AFTER_JOINING_MS) >= CHIME_AT
        attended = false
      }

  fun ended() { light = null }

  /** How long ago the light came on; 0 when it isn't. */
  fun sinceStartMs(now: Long = MonotonicMs.now()): Long = light?.let { now - it.sinceMs } ?: 0L

  fun noteAttended() { attended = true }

  /** 0 at the start of the ramp, 1 at full brightness and while it holds. */
  fun progress(light: Light, now: Long = MonotonicMs.now()): Float =
      ((now - light.sinceMs) / (light.rampMinutes * 60_000f)).coerceIn(0f, 1f)

  fun chimeDue(light: Light, progress: Float): Boolean = light.chime && progress >= CHIME_AT

  /** True once, when it is time for [light]'s chime. */
  fun takeChime(light: Light, progress: Float): Boolean {
    if (chimed || !chimeDue(light, progress)) return false
    chimed = true
    return true
  }
}

/** Milliseconds that a clock or time-zone change can't move. (Plain JVM, unlike SystemClock.) */
internal object MonotonicMs {
  fun now(): Long = System.nanoTime() / 1_000_000L
}
