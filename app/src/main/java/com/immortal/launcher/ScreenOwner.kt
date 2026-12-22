/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * The one answer to "may the photo frame take the screen?". Everything that starts, relaunches or uncovers the frame,
 * and everything that turns the screen off by itself, asks here, so a new owner is added in one place. (Before this,
 * each caller kept its own list and a ringing alarm was on none of them: the photos covered Dismiss and Snooze.)
 *
 * Plain JVM state only: [DreamPolicy] and the tests read it without a Looper.
 */
internal object ScreenOwner {
  enum class Owner(val log: String) {
    ALARM("an alarm is ringing"),
    WAKE_LIGHT("the sunrise light is on"),
    ROUTINE("a routine is on screen"),
    // Android 10 disables the system dialog's Install button while another window pauses it.
    INSTALL("an install confirmation is on screen"),
    VIDEO("a YouTube video is playing"),
  }

  fun current(): Owner? = waking() ?: when {
    RoutineScreenState.ownsScreen() -> Owner.ROUTINE
    InstallAutoConfirm.isArmed() -> Owner.INSTALL
    YtVideoScreenState.ownsScreen() -> Owner.VIDEO
    else -> null
  }

  fun ownsScreen(): Boolean = current() != null

  /** A ringing alarm or the sunrise light: these also keep the screen from being turned off by a timer. */
  fun waking(): Owner? = when {
    AlarmRinging.current() != null -> Owner.ALARM
    WakeLightState.current() != null -> Owner.WAKE_LIGHT
    else -> null
  }

  /**
   * Clears the way for a ring or the light that is about to open: the state is already set, so ending the dream here
   * can't bring the frame back. Lights the panel first, as routines do. Main thread.
   */
  fun makeWay(context: Context) {
    ScreenControl.wake(context)
    if (cardsWait()) cardsStepAside()
    runCatching { PinnedAppScreensaver.yieldToWaking() }.onFailure { Log.w(TAG, "pinned frame didn't yield", it) }
    runCatching { ImmortalDreamNavigation.endDream() }.onFailure { Log.w(TAG, "dream didn't end", it) }
  }

  /**
   * The household's full-screen cards (dinner call, timer done, doorbell) are drawn above every Activity, so while an
   * alarm rings they would hide Dismiss and Snooze. They sound at once (the alarm dips for them), the ring screen says
   * so in a line ([RingNotes]), other Portals show them as usual, and here they wait their turn. The sunrise light may be
   * covered (a tap brings it back), and a smoke, leak or gas takeover always comes first.
   */
  fun cardsWait(): Boolean = waking() == Owner.ALARM

  private fun cardsStepAside() {
    listOf(DinnerCardOverlay::stepAside, SharedTimerPresenter::stepAside, DoorbellCardOverlay::stepAside,
        FollowMeCardOverlay::hide).forEach { stepAside ->
      runCatching { stepAside() }.onFailure { Log.w(TAG, "a card didn't step aside", it) }
    }
  }

  /** The ring is over: cards that arrived or were up during it show for whatever is left of their time. */
  fun ringEnded(context: Context) {
    if (cardsWait()) return
    RingNotes.clearAll()
    listOf({ DinnerCardOverlay.stepBack() }, { DoorbellCardOverlay.stepBack() },
        { SharedTimerPresenter.hostReady(context.applicationContext) }).forEach { stepBack ->
      runCatching { stepBack() }.onFailure { Log.w(TAG, "a card didn't come back", it) }
    }
  }

  /**
   * Puts the ringing alarm or the sunrise light back in front; false when neither is on. The last line of defence for
   * a frame (or Home) that opens anyway: a remote command, or a launch already in flight when the alarm fired.
   */
  fun reclaim(context: Context): Boolean {
    val intent = AlarmRinging.current()?.let { AlarmRingActivity.intent(context, it) }
        ?: WakeLightState.current()?.let { WakeLightActivity.intent(context, it) }
        ?: return false
    Log.i(TAG, "${waking()?.log}; bringing it back in front")
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)) }
        .onFailure { Log.w(TAG, "couldn't bring the alarm back in front", it) }
    return true
  }

  private const val TAG = "ImmortalScreen"
}
