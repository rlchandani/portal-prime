/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

/**
 * microWakeWord's decision rule, as an immutable value: the mean of the last [WINDOW] model probabilities
 * (one per 30 ms) must exceed [CUTOFF].
 *
 * The model's published `hey_jarvis` setting is a mean over 5 above 0.97. Through Family's far-field mic a real
 * "Hey Jarvis" often peaks just below that. On 2026-11-22, on Family, with [WakeAgc], 68 attempts were played from
 * the Mac speaker at three loudness levels, four of them a plain "Jarvis" that this model never hears. Over 5 above
 * 0.97 woke on 25 of them; over 3 above 0.5 woke on 50. Over about 5 minutes of ordinary speech (including "Hey
 * Siri", "Harvey" and "Travis"), the highest 3-window mean was 0.05.
 *
 * The owner chose recall first, so the cutoff is deliberately low. False wakes on music and TV at this cutoff are not
 * yet measured. Pure.
 *
 * [recent] holds raw uint8 outputs (probability × 256), newest last.
 */
internal data class WakeScore(val recent: List<Int> = emptyList()) {
  /** The score after one more model output [q8] (0..255). */
  fun next(q8: Int): WakeScore = WakeScore((recent + q8.coerceIn(0, MAX_Q8)).takeLast(WINDOW))

  /** The smoothed probability, 0 until the window is full. */
  val mean: Float get() = if (recent.size < WINDOW) 0f else recent.sum().toFloat() / (WINDOW * Q8_ONE)

  val triggered: Boolean get() = mean > CUTOFF

  companion object {
    const val WINDOW = 3
    const val CUTOFF = 0.5f
    private const val Q8_ONE = 256f
    private const val MAX_Q8 = 255
  }
}
