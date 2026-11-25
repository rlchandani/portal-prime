/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

/**
 * The stage-1 -> stage-2 combination rule, as a pure value (like [WakeFireGate]). A stage-1 microWakeWord fire that
 * has already passed [WakeFireGate] is confirmed only when the owner-specific [WakeVerifier] agrees; otherwise it is
 * rejected and the detector keeps listening.
 *
 * Crucially, when no verifier is staged ([score] == null) the fire is confirmed unchanged — the detector is stage-1
 * only, with no regression. Lowering the stage-1 cutoff for recall is therefore safe ONLY in combination with a staged
 * verifier (stage-1 recall, stage-2 precision); the stage-1 cutoff lives independently in the model manifest
 * ([WakeModelManifest] `micro.probability_cutoff` / [WakeScore.cutoff]) and the stage-2 [threshold] in the verifier
 * JSON, so each can be tuned on its own.
 */
internal object WakeVerifyGate {
  sealed interface Decision {
    /** Confirm the wake (no verifier staged, or the verifier cleared its threshold). */
    data object Confirm : Decision

    /** The verifier rejected the fire; keep listening. Numbers only, for the log. */
    data class Reject(val score: Double, val threshold: Double) : Decision
  }

  /** [score] is the verifier's sigmoid output, or null when no verifier is staged. */
  fun decide(score: Double?, threshold: Double): Decision =
      if (score == null || score >= threshold) Decision.Confirm else Decision.Reject(score, threshold)
}
