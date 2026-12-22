/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/**
 * Whether a smoke, leak, gas or CO takeover has the screen. Windows of the same kind stack in the order they were
 * added, so nothing is redrawn to win: while this is up no other full-screen card is added at all
 * ([ScreenOwner.cardsWait]). Kept by [ControlCenterBanners] with the alert it holds, a parked one included.
 */
internal object CriticalTakeover {
  @Volatile var up = false
    private set

  /** Main thread. Call before the takeover is drawn: cards already showing leave first. */
  fun set(context: Context?, now: Boolean) {
    if (now == up) return
    up = now
    if (now) ScreenOwner.cardsStepAside() else context?.let(ScreenOwner::ownerEnded)
  }
}
