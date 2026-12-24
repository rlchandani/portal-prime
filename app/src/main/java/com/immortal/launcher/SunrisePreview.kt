/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The one-minute look at the sunrise light from its settings page. It belongs to its [WakeLightActivity] alone and
 * never becomes [WakeLightState]'s light, so nothing brings it back, reports it as missed or takes it for a wake-up.
 */
internal class SunrisePreview(val light: WakeLightState.Light, chimed: Boolean = false) {
  var chimed: Boolean = chimed
    private set

  /** False once it has been at full brightness for [HOLD_MS], or as soon as a real alarm or light is on ([waking]). */
  fun on(waking: Boolean, now: Long = MonotonicMs.now()): Boolean =
      !waking && now - light.sinceMs in 0 until RAMP_MINUTES * 60_000L + HOLD_MS

  /** True once, when it is time for the chime. A real light's chime is counted separately. */
  fun takeChime(progress: Float): Boolean {
    if (chimed || !WakeLightState.chimeDue(light, progress)) return false
    chimed = true
    return true
  }

  companion object {
    const val RAMP_MINUTES = 1
    /** How long the preview stays at full brightness before it closes itself. */
    const val HOLD_MS = 5_000L

    fun started(chime: Boolean, now: Long = MonotonicMs.now()) = SunrisePreview(WakeLightState.Light(RAMP_MINUTES, chime, now))
  }
}
