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

  @Volatile private var light: Light? = null

  fun totalMs(light: Light): Long = (light.rampMinutes + HOLD_MINUTES) * 60_000L

  fun active(light: Light?, now: Long): Light? = light?.takeIf { now - it.sinceMs in 0 until totalMs(it) }

  fun current(now: Long = MonotonicMs.now()): Light? = active(light, now)

  fun started(rampMinutes: Int, chime: Boolean, now: Long = MonotonicMs.now()): Light =
      Light(rampMinutes.coerceIn(1, 60), chime, now).also { light = it }

  fun ended() { light = null }
}

/** Milliseconds that a clock or time-zone change can't move. (Plain JVM, unlike SystemClock.) */
internal object MonotonicMs {
  fun now(): Long = System.nanoTime() / 1_000_000L
}
