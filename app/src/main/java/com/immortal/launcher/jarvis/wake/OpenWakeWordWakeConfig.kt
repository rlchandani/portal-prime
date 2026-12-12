/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import com.immortal.launcher.BuildConfig

/**
 * The switch and tuning for the production-grade, FREE, fully-offline **openWakeWord** "hey jarvis"
 * wake engine ([OpenWakeWordWake]). Unlike the Picovoice [PorcupineWakeConfig] this needs no secret:
 * openWakeWord runs three bundled ONNX models on-device with no key and no phone-home, so the only
 * gate is the compile-time master flag.
 *
 * [isEnabled] is OFF by default. It turns on only when the build sets `-PportalOwwWake=true`
 * ([BuildConfig.OWW_WAKE_ENABLED]); until then the bundled microWakeWord detector ([WakeMic]) stays
 * in charge and nothing about today's behaviour changes. Pure; reads only a generated build constant.
 */
internal object OpenWakeWordWakeConfig {
  /**
   * The classifier threshold, range [0, 1]: a smoothed score at or above it is a detection. Higher =
   * fewer false fires but more misses; lower = the reverse. Set for the PERSONALIZED "Hey Jarvis" head
   * (trained on the owner's own voice, tools/wake/train): on held-out real "Hey Jarvis" takes that head
   * scores 0.80–0.94 (median 0.90) while room/ambient stays ≤0.77 — vs the stock head's ~0.11 on the same
   * voice. On-device dry-run confirmed the owner's real "Hey Jarvis" lands 0.90–0.95 while quiet room is
   * 0.01–0.10. After retraining on the owner's real office speech (v2) live recall needed a lower bar,
   * so the compiled default is 0.6 and the exact value is tuned LIVE per household via [WakeThresholdTune]
   * (fleet `wake_threshold`) without a rebuild. Lower = hears you more easily but more false fires.
   */
  // 2026-12-05, re-scoring 1,306 real Family room clips (5.2 days) and 42 owner takes with this head: false fires per
  // day 6.9 at 0.45, 3.1 at 0.6, 0.6 at 0.80; the owner's "Hey Jarvis" scores 0.90–0.92 at every setting up to 0.85.
  const val DEFAULT_THRESHOLD = 0.8f

  /** The detection threshold [OpenWakeWordWake] fires at — the live [WakeThresholdTune] override if set,
   * else [DEFAULT_THRESHOLD]. Clamped to a sane open interval by the engine. */
  fun threshold(context: Context): Float = WakeThresholdTune.override(context)
      ?: if (WakeEngineChoice.livekit(context)) {
        // Frozen S6: 0.60 behind the speaker check; 0.75 when stage 1 runs alone (1 false accept in 71 h at 0.744).
        if (SpeakerVerifier.locate(context) != null && WakeVerifierMode.mode(context) != WakeVerifierMode.OFF)
          LiveKitScorer.S6_THRESHOLD else LiveKitScorer.DEFAULT_THRESHOLD
      } else DEFAULT_THRESHOLD

  /**
   * True only when the openWakeWord engine is compiled in (`-PportalOwwWake=true`). Defaults OFF, so
   * the bundled detector keeps running until the flag is flipped. No key is ever required.
   */
  fun isEnabled(): Boolean = BuildConfig.OWW_WAKE_ENABLED

  /** The engine this Portal runs: the per-Portal fleet choice ([WakeEngineChoice]) over the build flag. */
  fun isEnabled(context: Context): Boolean = WakeEngineChoice.owwOn(context)
}
