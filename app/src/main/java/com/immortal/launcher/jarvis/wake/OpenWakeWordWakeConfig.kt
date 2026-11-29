/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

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
   * 0.01–0.10 and in-between talk ≤0.41, so 0.85 catches every real wake with margin and rejects the rare
   * 0.80–0.85 blip. Tunable from on-device [monitor] dry-run data if the household changes.
   */
  const val DEFAULT_THRESHOLD = 0.85f

  /** The detection threshold [OpenWakeWordWake] fires at. Clamped to a sane open interval by the engine. */
  fun threshold(): Float = DEFAULT_THRESHOLD

  /**
   * True only when the openWakeWord engine is compiled in (`-PportalOwwWake=true`). Defaults OFF, so
   * the bundled detector keeps running until the flag is flipped. No key is ever required.
   */
  fun isEnabled(): Boolean = BuildConfig.OWW_WAKE_ENABLED
}
