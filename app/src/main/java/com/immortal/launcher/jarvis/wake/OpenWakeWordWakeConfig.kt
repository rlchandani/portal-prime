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
   * fewer false fires but more misses; lower = the reverse. Tuned DOWN from openWakeWord's 0.5 library
   * default because real normal-volume, Indian-accented, far-field speech scores lower than the
   * uniform-level synthetic clips openWakeWord was trained on (measured ~0.13–0.52 at normal volume vs
   * 0.76–0.96 when shouting). The main session will fine-tune this from on-device [monitor] dry-run data.
   */
  const val DEFAULT_THRESHOLD = 0.4f

  /** The detection threshold [OpenWakeWordWake] fires at. Clamped to a sane open interval by the engine. */
  fun threshold(): Float = DEFAULT_THRESHOLD

  /**
   * True only when the openWakeWord engine is compiled in (`-PportalOwwWake=true`). Defaults OFF, so
   * the bundled detector keeps running until the flag is flipped. No key is ever required.
   */
  fun isEnabled(): Boolean = BuildConfig.OWW_WAKE_ENABLED
}
