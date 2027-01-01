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

  /**
   * [ends] for the page of a video message. While one is made ([making]) every screen-off closes it, also on a lit screen: a
   * doorbell, a timer or an announcement can have lit it again after somebody pressed power, and camera and microphone are
   * open. That an old message can close a page just opened is the lesser harm. One that only plays has nothing open.
   */
  fun endsMessage(action: String?, interactive: Boolean?, making: Boolean): Boolean =
      if (making) endsMicrophone(action) else ends(action, interactive)

  /** For every page that records or sends this room's sound: each screen-off ends it, whatever has lit the screen again. */
  fun endsMicrophone(action: String?): Boolean = action == Intent.ACTION_SCREEN_OFF

  /** Android's message is two seconds late at most, as far as seen; the call page that is younger can have met an old one. */
  const val YOUNG_PAGE_MS = 3_000L

  /**
   * [ends] for the call page. A lit screen doesn't show that the message is old: an alarm, a doorbell, a timer or an
   * announcement can have lit it again after somebody pressed power on this call. So it is taken for old only when the page
   * was started just now ([pageAgeMs], time since boot), as by a call that came in while the screen went off, and that call
   * [waitsForPerson] ([CallUnderWaking.waitsForPerson]): it has no microphone and must not be lost. In every other case the
   * call ends: an answered one, one placed here, and a drop-in or an automatic answer, which would open the microphone a
   * moment after somebody switched the screen off.
   */
  fun endsCall(action: String?, interactive: Boolean?, stopped: Boolean, pageAgeMs: Long, waitsForPerson: Boolean): Boolean =
      action == Intent.ACTION_SCREEN_OFF &&
          (interactive != true || stopped || !waitsForPerson || pageAgeMs !in 0 until YOUNG_PAGE_MS)
}
