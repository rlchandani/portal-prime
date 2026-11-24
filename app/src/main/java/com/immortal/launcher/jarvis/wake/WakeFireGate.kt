/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

/**
 * An orthogonal defence against wake-word false fires, independent of the model's own probability.
 *
 * On Family, live logs showed the model false-fires on quiet ambient conversation that [WakeAgc] has amplified
 * heavily: the false fires clustered at high AGC gain (≈7–32×) on near-silent / quiet input (pre-AGC RMS ≈ -40 to
 * -85 dBFS), while the owner's REAL wakes landed at gain ≈1.0–1.4 on loud, close speech (pre-AGC RMS ≈ -20 to
 * -30 dBFS). In other words: audio that only scores high because it was massively amplified is almost always a false
 * positive. This gate rejects exactly that case while letting every genuinely loud/close wake through.
 *
 * The rule (combined so a genuinely loud wake ALWAYS passes, a quiet-ambient-amplified one is rejected):
 *
 *   fire  ⇔  gainAtFire ≤ [MAX_FIRE_GAIN]   OR   preAgcRmsDbfs ≥ [MIN_FIRE_RMS_DBFS]
 *
 * - A loud, close "Hey Jarvis" sits at gain ≈1 (≤ cap) AND high RMS (≥ floor) — it passes on both counts, so there is
 *   zero regression on the owner's real wakes.
 * - A quiet-ambient false fire sits at high gain (> cap) AND low RMS (< floor) — it fails both, and is rejected.
 * - The two signals are inversely linked (the AGC lowers its gain exactly when the input is loud), so the OR is
 *   deliberately permissive toward recall: either signal alone saying "a real, close speaker" is enough to fire.
 *
 * The thresholds are chosen to sit cleanly in the gap the live data showed between the two populations (real gain
 * 1.0–1.4 vs false 7–32; real RMS -20…-30 vs false -40…-85 dBFS) and are exposed as named constants for on-device
 * tuning. [score] is carried so the rejection log can report what the model thought; it is not part of the rule,
 * because false fires score just as high as real wakes — that is precisely why this orthogonal gate exists.
 *
 * Pure and immutable: no Android types, no I/O, no state. The whole decision is JVM-tested ([WakeFireGateTest]).
 */
internal object WakeFireGate {
  /**
   * The effective [WakeAgc] gain at or below which a wake always fires regardless of measured energy: the speaker was
   * loud/close enough that the AGC barely amplified. Real wakes measured 1.0–1.4×; the false-fire cluster began at
   * ≈7×. 5× sits in that gap with comfortable margin above every real wake and below every false fire seen.
   */
  const val MAX_FIRE_GAIN = 5f

  /**
   * The UNAMPLIFIED (pre-AGC) RMS floor, in dBFS, at or above which a wake always fires regardless of gain: the input
   * was genuinely loud. Real wakes measured -20…-30 dBFS; the false-fire cluster was quieter than -40 dBFS. -35 dBFS
   * sits in that gap — above every false fire's quiet input, below every real wake's loud input.
   */
  const val MIN_FIRE_RMS_DBFS = -35.0

  sealed interface Decision {
    /** The wake is a real, loud/close speaker: hand off as usual. */
    data object Fire : Decision

    /** A quiet-ambient-amplified false positive: suppress the fire and keep listening. [reason] is for the log only. */
    data class Reject(val reason: String) : Decision
  }

  /**
   * Decide whether a model trigger should fire. [preAgcRmsDbfs] is the raw input RMS over the detection window in
   * dBFS (null for digital silence — a silenced client — which can never be a real wake). [gainAtFire] is the
   * effective [WakeAgc] gain at the trigger. [score] is the smoothed model probability (0..1), carried for the log.
   */
  fun decide(preAgcRmsDbfs: Double?, gainAtFire: Float, score: Float): Decision {
    val loudInput = preAgcRmsDbfs != null && preAgcRmsDbfs >= MIN_FIRE_RMS_DBFS
    val gentleGain = gainAtFire <= MAX_FIRE_GAIN
    if (loudInput || gentleGain) return Decision.Fire
    val rms = preAgcRmsDbfs?.let { "%.1f".format(it) } ?: "silent"
    return Decision.Reject(
        "quiet ambient, gain=${"%.1f".format(gainAtFire)} rms=$rms dBFS score=${"%.2f".format(score)}")
  }
}
