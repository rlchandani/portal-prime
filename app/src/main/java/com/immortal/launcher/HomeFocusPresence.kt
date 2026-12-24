/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.app.Activity
import android.os.Handler
import android.os.Looper
import com.immortal.launcher.jarvis.wake.HearthpaneWake

/** Whether Home, still in front once [SETTLE_MS] has passed, may say the photo frame is gone. */
internal object HomeFocusPolicy {
  /**
   * An interrupted dream gives Home focus for about half a second before [DreamPolicy] reopens the frame. Reporting
   * that gap would send Home Assistant a false "interactive" and could start a camera glance.
   */
  const val SETTLE_MS = 2_000L

  fun frameIsGone(homeFocused: Boolean, frameLayerShown: Boolean, dreaming: Boolean): Boolean =
      homeFocused && !frameLayerShown && !dreaming
}

/**
 * Ends a stale "dreaming" when Home is back in front without a tap. The idle photo frame is an Activity, so something
 * that closes it by itself (an app installer's dialog, for one) fires no dream-stop, and presence stayed "dreaming"
 * over Home until the frame's next turn.
 */
internal class HomeFocusPresence(
    private val post: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val frameIsGone: () -> Boolean,
    private val report: () -> Unit,
) {
  private val settled = Runnable { if (frameIsGone()) report() }

  fun changed(hasFocus: Boolean) {
    cancel(settled)
    if (hasFocus) post(settled, HomeFocusPolicy.SETTLE_MS)
  }

  fun stop() = cancel(settled)

  companion object {
    fun of(home: Activity): HomeFocusPresence {
      val main = Handler(Looper.getMainLooper())
      return HomeFocusPresence(
          post = { task, ms -> main.postDelayed(task, ms) },
          cancel = main::removeCallbacks,
          frameIsGone = {
            HomeFocusPolicy.frameIsGone(homeFocused = home.hasWindowFocus() && !home.isFinishing,
                frameLayerShown = ScreensaverOverlayState.shown, dreaming = HearthpaneWake.dreaming())
          },
          report = { PresenceHub.onAppFocused(home) })
    }
  }
}
