/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The room call [Calling] is ringing or running, for whatever would turn the screen off by itself: that ends a call.
 * Plain JVM state, so [SleepScheduler] and its tests read it without starting the calling runtime.
 */
internal object CallInProgress {
  /** The call's id, or null when there is none. The card shown after a call is not a call. */
  @Volatile var id: String? = null
    private set

  fun follow(state: CallState) { id = state.call?.id }
}
