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

  /** A call, ours or another app's, rings or runs on this Portal. */
  fun here(context: Context): Boolean = call != null || RoutineScheduler.inCall(context)
}

/**
 * The call page's screen-off listener. It stays on while the call goes on under an alarm: the page itself has stopped
 * by then, and a dark screen must still end the call.
 */
internal class CallScreenWatch(private val listen: () -> Unit, private val drop: () -> Unit) {
  private var on = false

  fun pageStarted() { if (!on) { on = true; listen() } }
  fun pageStopped(covered: Boolean) { if (!covered) end() }
  fun end() { if (on) { on = false; drop() } }
}

/**
 * A call whose page is covered by a ringing alarm goes on, sound only ([ActiveCall.covered]), and the ring page says so
 * ([AlarmCallBar]). It is kept only while that page is really in front: another app or the screen going off still ends
 * the call, and so does leaving the call page for Home, although Home then brings the ring back. The sunrise light keeps
 * no call: it can stay for an hour and a half and says nothing about an open microphone.
 * Main thread, except [wakingEnded] (Jarvis may stop an alarm from its own thread).
 */
internal object CallUnderWaking {
  /** Real ring pages now started; a preview from Settings is not one. */
  @Volatile private var pages = 0
  /** Somebody is leaving the call page (Home), as opposed to an alarm opening over it. */
  private var leaving = false
  internal var hangUp: () -> Unit = { Calling.left() }

  fun pageStarted() { pages++ }

  /**
   * Android's onUserLeaveHint. It comes before Home's onResume, which puts the ring page in front again before the call
   * page stops: by then only this tells Home from the alarm itself, whose start is marked as nobody's doing
   * ([AlarmRingActivity.intent]).
   */
  fun callPageLeft() { leaving = true }

  /** The call page is (still or again) in front, for example after a permission question. */
  fun callPageShown() { leaving = false }

  /** The call page stopped: true when the call goes on underneath. */
  fun keeps(call: ActiveCall?): Boolean = call != null && !leaving && pages > 0 &&
      ScreenOwner.waking() == ScreenOwner.Owner.ALARM && !answersItself(call)

  /** It would open the microphone with nobody able to see "Not now", so it is turned away, as when anything covers it. */
  private fun answersItself(call: ActiveCall): Boolean = call.direction == CallDirection.INCOMING && call.phase.beforeAnswer &&
      (call.phase == CallPhase.COUNTDOWN || call.autoAnswerAtMs != null)

  /** An incoming call that only opens when a person here taps Answer; until then it can have neither microphone nor camera. */
  fun waitsForPerson(call: ActiveCall?): Boolean =
      call != null && call.direction == CallDirection.INCOMING && call.phase.beforeAnswer && !answersItself(call)

  /** [finishing]: closed for good, not left for Home. [rebuilding]: the Portal was turned. */
  fun pageStopped(finishing: Boolean, rebuilding: Boolean) {
    pages = (pages - 1).coerceAtLeast(0)
    if (rebuilding || pages > 0 || CallNow.call?.covered != true) return
    if (finishing && ScreenOwner.waking() == ScreenOwner.Owner.ALARM) return // the next ring's page takes over
    Log.i(TAG, "ending call: left the alarm over it")
    hangUp()
  }

  /**
   * The ring is over: the call page comes back. Its own task may lie below the one the alarm opened in, so
   * closing the alarm page alone could show something else.
   */
  fun wakingEnded(context: Context) {
    val call = CallNow.call ?: return
    if (pages > 0) CallActivity.open(context) else if (call.covered) hangUp()
  }

  internal fun resetForTest() { pages = 0; leaving = false; hangUp = { Calling.left() }; CallNow.flow.value = CallState() }

  private const val TAG = "HearthpaneCalling"
}
