/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

/**
 * A "Hey Jarvis" that came close but didn't fire: the peak of a score bump that rose past [floor] and fell back below
 * [reset] without reaching the threshold. Only the number is kept — never audio — so missed tries can be counted and the
 * threshold set from real scores (owner, 2026-12-05: "it didn't trigger all the time"). Pure; one per engine thread.
 */
internal class WakeNearMiss(private val floor: Float = FLOOR, private val reset: Float = RESET) {
  private var peak = 0f

  /** Feed each score; returns a finished near-miss's peak (below [threshold]) once its bump has passed, else null. */
  fun feed(score: Float, threshold: Float): Float? {
    if (score >= floor) {
      if (score > peak) peak = score
      return null
    }
    if (score < reset && peak > 0f) {
      val p = peak
      peak = 0f
      return p.takeIf { it < threshold }
    }
    return null
  }

  /** A fire consumed the bump. */
  fun clear() { peak = 0f }

  companion object {
    const val FLOOR = 0.4f
    const val RESET = 0.2f
  }
}
