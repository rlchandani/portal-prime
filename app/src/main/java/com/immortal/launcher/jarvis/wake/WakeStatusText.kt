/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

/** What Settings › Jarvis says under the "Hey Jarvis" switch: what the microphone is really doing, never the wish. Pure. */
internal object WakeStatusText {
  fun line(on: Boolean, decision: WakePolicy.Decision?, micActive: Boolean, recording: Boolean,
      problem: String? = null): String = when {
    problem != null && !micActive -> "Off: $problem. It stays off until it is set again."
    !on -> if (micActive) "Stopping…" else "Off. Hearthpane isn't using the microphone for “Hey Jarvis”."
    decision is WakePolicy.Decision.Pause ->
        if (decision.reason == WakePolicy.Reason.DISABLED) "Starting…" else "Paused: ${reason(decision.reason)}."
    !micActive -> "Starting…"
    recording -> "Recording this room for a listening test. Jarvis doesn't answer."
    else -> "Listening now."
  }

  private fun reason(reason: WakePolicy.Reason): String = when (reason) {
    WakePolicy.Reason.OPERATOR_OFF -> "switched off for this Portal by whoever manages it"
    WakePolicy.Reason.MUTED -> "muted. Press and hold the Jarvis mic to turn it back on"
    WakePolicy.Reason.NO_PERMISSION -> "Hearthpane may not use the microphone"
    WakePolicy.Reason.NO_MODEL -> "“Hey Jarvis” can't run on this Portal"
    else -> reason.log
  }
}
