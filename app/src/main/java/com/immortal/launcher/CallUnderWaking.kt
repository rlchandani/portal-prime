/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow

/** The call state [Calling] keeps. Plain JVM state, so the alarm and sunrise code (and their tests) read it without a Looper. */
internal object CallNow {
  val flow = MutableStateFlow(CallState())
  val call: ActiveCall? get() = flow.value.call
}

/**
 * A call whose page is covered by a ringing alarm or the sunrise light goes on, sound only ([ActiveCall.covered]). It is
 * kept only while that page is really in front: Home, another app or the screen going off still ends the call.
 * Main thread, except [wakingEnded] (Jarvis may stop an alarm from its own thread).
 */
internal object CallUnderWaking {
  /** Real ring and light pages now started; a preview from Settings is not one. */
  @Volatile private var pages = 0
  internal var hangUp: () -> Unit = { Calling.left() }

  fun pageStarted() { pages++ }

  /** The call page stopped: true when the call goes on underneath. */
  fun keeps(call: ActiveCall?): Boolean = call != null && pages > 0 && ScreenOwner.waking() != null && !answersItself(call)

  /** It would open the microphone with nobody able to see "Not now", so it is turned away, as when anything covers it. */
  private fun answersItself(call: ActiveCall): Boolean = call.direction == CallDirection.INCOMING && call.phase.beforeAnswer &&
      (call.phase == CallPhase.COUNTDOWN || call.autoAnswerAtMs != null)

  /** [finishing]: closed for good, not left for Home. [rebuilding]: the Portal was turned. */
  fun pageStopped(finishing: Boolean, rebuilding: Boolean) {
    pages = (pages - 1).coerceAtLeast(0)
    if (rebuilding || pages > 0 || CallNow.call?.covered != true) return
    if (finishing && ScreenOwner.waking() != null) return // the next ring's page takes over
    Log.i(TAG, "ending call: left the alarm over it")
    hangUp()
  }

  /**
   * The ring or the light is over: the call page comes back. Its own task may lie below the one the alarm opened in, so
   * closing the alarm page alone could show something else.
   */
  fun wakingEnded(context: Context) {
    val call = CallNow.call ?: return
    if (pages > 0) CallActivity.open(context) else if (call.covered) hangUp()
  }

  internal fun resetForTest() { pages = 0; hangUp = { Calling.left() }; CallNow.flow.value = CallState() }

  private const val TAG = "HearthpaneCalling"
}
