/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Intent

/**
 * Android delivers ACTION_SCREEN_OFF late, on a busy Portal by two seconds. A call that came in meanwhile has turned the screen
 * on again and must not end by that old message. Every later screen-off sends its own message, which counts. Pure.
 */
internal object CallScreenOff {
  /** [interactive]: PowerManager.isInteractive read now; null when unknown, which ends the call: never camera or mic unseen. */
  fun ends(action: String?, interactive: Boolean?): Boolean =
      action == Intent.ACTION_SCREEN_OFF && interactive != true

  /** Where the call page is. [OPENING]: started and not yet in front, as when a call has just lit the screen. */
  enum class Page {
    OPENING, FRONT, PAUSED, STOPPED;

    companion object {
      fun of(stopped: Boolean, resumed: Boolean, hasBeenInFront: Boolean): Page = when {
        stopped -> STOPPED
        resumed -> FRONT
        hasBeenInFront -> PAUSED
        else -> OPENING
      }
    }
  }

  /**
   * [ends] for the call page. A lit screen shows that the message is old only if the call itself can have lit it. While
   * something else that lights it is on or coming ([waking]: an alarm, the sunrise light, a critical alert), somebody may
   * well have pressed power on this call a moment before, and then its microphone must not stay open. Only a call nobody
   * has answered yet, whose page is just opening, is still believed: it has no microphone, and must not be lost.
   */
  fun endsCall(action: String?, interactive: Boolean?, page: Page, waking: Boolean, answered: Boolean): Boolean = when {
    action != Intent.ACTION_SCREEN_OFF -> false
    interactive != true || page == Page.STOPPED -> true
    waking -> page != Page.OPENING || answered
    else -> false
  }
}
