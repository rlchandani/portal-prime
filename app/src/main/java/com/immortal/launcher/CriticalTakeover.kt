/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log

/**
 * Whether a smoke, leak, gas or CO takeover has the screen. Windows of the same kind stack in the order they were
 * added, so nothing is redrawn to win: while this is up no other full-screen card is added at all
 * ([ScreenOwner.cardsWait]). Kept by [ControlCenterBanners] with the alert it holds, a parked one included.
 */
internal object CriticalTakeover {
  /** The message overlay. */
  internal interface Messages {
    fun stepAside()
    fun stepBack()
  }

  @Volatile var up = false
    private set
  /** Replaceable so tests can watch it. */
  internal var messages: () -> Messages = { NotificationOverlay.turns }

  /**
   * Main thread. Call before the takeover is drawn or the panel lit: cards already showing leave first. [attended]:
   * somebody answered it, rather than its time running out.
   */
  fun set(context: Context?, now: Boolean, attended: Boolean = true) {
    if (now == up) return
    up = now
    if (now) {
      context?.let(SleepScheduler::onWakingStarted)
      ScreenOwner.cardsStepAside()
      runCatching { messages().stepAside() }.onFailure { Log.w("ImmortalScreen", "a message didn't step aside", it) }
    } else {
      context?.let { ScreenOwner.ownerEnded(it, attended) }
      runCatching { messages().stepBack() }.onFailure { Log.w("ImmortalScreen", "a message didn't come back", it) }
    }
  }
}
