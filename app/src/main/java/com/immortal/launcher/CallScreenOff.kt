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
}
