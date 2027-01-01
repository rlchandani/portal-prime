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
    CRITICAL("a critical alert is up"),
    ALARM("an alarm is ringing"),
    WAKE_LIGHT("the sunrise light is on"),
    ROUTINE("a routine is on screen"),
    // Android 10 disables the system dialog's Install button while another window pauses it.
    INSTALL("an install confirmation is on screen"),
    VIDEO("a YouTube video is playing"),
    // The frame over the page would end it. One that a person starts does ([IntercomFrame]).
    LISTENING("this Portal is listening to another room"),
  }

  fun current(): Owner? = interrupting() ?: when {
    RoutineScreenState.ownsScreen() -> Owner.ROUTINE
    InstallAutoConfirm.isArmed() -> Owner.INSTALL
    YtVideoScreenState.ownsScreen() -> Owner.VIDEO
    LanAudioSessions.anyListening -> Owner.LISTENING
    else -> null
  }

  fun ownsScreen(): Boolean = current() != null

  /** What no routine, card, request or shared link may open over: a critical alert first, then [waking]. */
  fun interrupting(): Owner? = if (CriticalTakeover.up) Owner.CRITICAL else waking()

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
   * covered (a tap brings it back). A critical takeover comes before everything, whichever started first.
   * A call coming in counts too: its page must be seen to be answered, and a drop-in's "Not now" runs out in seconds. One
   * that answered by itself counts to its end: nobody here opened this camera, so the page that says so stays in sight.
   */
  fun cardsWait(): Boolean = CriticalTakeover.up || waking() == Owner.ALARM || callHasScreen()

  /** A call keeps the cards away now. They are kept for it ([OverlayHold.waiting]): its page doesn't name them. */
  fun callHasScreen(): Boolean = takesScreen(CallNow.call)

  /** Somebody calls and nobody here has answered yet, or the call (a drop-in) opened by itself. Pure. */
  fun takesScreen(call: ActiveCall?): Boolean = call != null && call.direction == CallDirection.INCOMING &&
      (call.phase.beforeAnswer || call.cameInByItself || call.autoAnswered)

  /**
   * A call took the screen or gave it back ([takesScreen]). Only the cards move, for a call changes nothing about the
   * night, the morning or the idle state. Looks at how things are now, so a late message does no harm. Main thread.
   */
  fun callTurned(context: Context) {
    if (callHasScreen()) return cardsStepAside()
    if (cardsWait()) return
    RingNotes.clearAll() // the cards say it themselves again
    cardsStepBack(context)
  }

  /** A card that gives way and may come back; each keeps its own deadline. Replaceable so tests can watch one. */
  internal interface WaitingCard {
    fun stepAside()
    fun stepBack(context: Context)
  }

  private val householdCards = listOf(
      card({ DinnerCardOverlay.stepAside() }) { DinnerCardOverlay.stepBack() },
      card({ DoorbellCardOverlay.stepAside() }) { DoorbellCardOverlay.stepBack() },
      card({ SharedTimerPresenter.stepAside() }) { SharedTimerPresenter.hostReady(it.applicationContext) },
      card({ FollowMeCardOverlay.hide() }) {})
  internal var cards: List<WaitingCard> = householdCards

  private fun card(aside: () -> Unit, back: (Context) -> Unit) = object : WaitingCard {
    override fun stepAside() = aside()
    override fun stepBack(context: Context) = back(context)
  }

  internal fun cardsStepAside() = cards.forEach { card ->
    runCatching { card.stepAside() }.onFailure { Log.w(TAG, "a card didn't step aside", it) }
  }

  private fun cardsStepBack(context: Context) {
    cards.forEach { card -> runCatching { card.stepBack(context) }.onFailure { Log.w(TAG, "a card didn't come back", it) } }
    LateNote.show()
  }

  /**
   * A ring or a critical takeover is over. While the other one still has the screen the cards keep waiting; after the
   * last one, each shows for whatever is left of its time, and the night, morning or idle state due by now is applied.
   */
  fun ownerEnded(context: Context, attended: Boolean) {
    if (waking() != Owner.ALARM && !callHasScreen()) RingNotes.clearAll() // the call page still shows them
    if (!cardsWait()) cardsStepBack(context)
    SleepScheduler.onWakingEnded(context, attended)
    if (waking() != Owner.ALARM) CallUnderWaking.wakingEnded(context)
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
