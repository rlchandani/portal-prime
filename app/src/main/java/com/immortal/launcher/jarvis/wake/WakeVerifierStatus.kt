/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONObject

/**
 * The fleet `wake_verifier` status. One mode drives two different gates: on a livekit Portal it is the stage-3 speaker
 * check ([SpeakerVerifier]); otherwise it is the legacy stage-2 verifier ([WakeVerifierStore]), which the livekit path
 * never uses. Reporting only the stage-2 file made a livekit Portal show the wrong threshold (0.910 vs 2.787), so the
 * status names the [gate] actually in force and lists both files. Pure, so the mapping is unit-tested.
 */
internal object WakeVerifierStatus {
  const val GATE_SPEAKER = "speaker"
  const val GATE_STAGE2 = "stage2"
  const val GATE_NONE = "none"

  fun json(mode: String, livekit: Boolean, stage2Threshold: Double?, speakerThreshold: Double?, speakerPeople: Int): JSONObject {
    val activeThreshold = if (livekit) speakerThreshold else stage2Threshold
    val gate = when {
      mode == WakeVerifierMode.OFF || activeThreshold == null -> GATE_NONE
      livekit -> GATE_SPEAKER
      else -> GATE_STAGE2
    }
    return JSONObject()
        .put("mode", mode)
        .put("gate", gate)
        .put("staged", activeThreshold != null)
        .put("threshold", activeThreshold ?: JSONObject.NULL)
        .put("speaker", JSONObject().put("staged", speakerThreshold != null)
            .put("threshold", speakerThreshold ?: JSONObject.NULL).put("people", speakerPeople)
            .put("active", gate == GATE_SPEAKER))
        .put("stage2", JSONObject().put("staged", stage2Threshold != null)
            .put("threshold", stage2Threshold ?: JSONObject.NULL).put("active", gate == GATE_STAGE2))
  }
}
