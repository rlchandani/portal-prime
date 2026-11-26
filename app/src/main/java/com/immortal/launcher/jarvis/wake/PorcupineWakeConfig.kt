/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import com.immortal.launcher.BuildConfig

/**
 * The production-grade Picovoice Porcupine wake engine's switch and secret ([PorcupineWake]).
 *
 * The AccessKey is injected at build time from the git-ignored `local.properties` key
 * `picovoice.accessKey` (see the app `build.gradle.kts` `localJavaString` helper — the same path
 * the YouTube OAuth secret already uses). It is never committed; an absent key compiles to `""`,
 * which keeps the engine inert and the bundled microWakeWord detector in charge.
 *
 * [isEnabled] is deliberately conservative: the engine runs only when BOTH the compile-time master
 * flag ([BuildConfig.PICOVOICE_WAKE_ENABLED], default OFF) is on AND an AccessKey is present. With
 * no key — the state until the owner provides one — the engine can never start. Pure; reads only
 * generated build constants.
 */
internal object PorcupineWakeConfig {
  /** Porcupine's own default detection sensitivity. Range [0, 1]: higher = fewer misses, more false fires. */
  const val DEFAULT_SENSITIVITY = 0.5f

  /** The runtime AccessKey injected from `local.properties` (`picovoice.accessKey`), or `""` when unset. */
  fun accessKey(): String = BuildConfig.PICOVOICE_ACCESS_KEY

  /**
   * True only when the Porcupine engine is both compiled-in (the `-PportalPicovoiceWake=true` master
   * flag) AND has an AccessKey. Defaults OFF, so the bundled detector keeps running until the owner
   * provides a key and the flag is flipped.
   */
  fun isEnabled(): Boolean = BuildConfig.PICOVOICE_WAKE_ENABLED && accessKey().isNotBlank()
}
