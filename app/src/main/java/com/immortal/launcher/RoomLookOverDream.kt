/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.Activity
import android.content.Context
import android.view.WindowManager
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * A press while the system screensaver shows our photos. Android gives no camera to an app under a dream, so the dream
 * first hands over to [PhotoFramePreviewActivity]; then the press goes its usual way from the start, with every check
 * again. One press, one handover. Nothing is counted here, and a dark screen stays dark.
 */
internal class RoomLookOverDream(
    private val screen: Screen,
    private val nowMs: () -> Long = MonotonicMs::now,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val log: (String) -> Unit,
) {
  internal interface Screen {
    /** Our own dream is up. */
    suspend fun dreaming(): Boolean
    /** Why this press would be refused even without the dream; null when nothing else is in the way. */
    suspend fun refusal(): RoomLookRefusal?
    /** Starts the handover; false when the dream has to stay. */
    suspend fun handOver(): Boolean
    /** The photo screen is in front with the focus, and the dream has ended. */
    suspend fun ready(): Boolean
    /** Too late: a handover still under way must not end the dream any more. */
    suspend fun giveUp()
  }

  /** What the Portal shows, read at one moment. */
  internal data class View(
      val dreamWindow: Boolean,
      /** Android's broadcast that a dream runs; its end comes a moment after the window is gone. */
      val dreamReported: Boolean,
      /** The resumed screen of ours; under a dream, the one below it. */
      val screen: Class<out Activity>?,
      val finishing: Boolean,
      val focused: Boolean,
      /** [ScreenOwner]: an alarm, a video, a routine or an install question. */
      val owned: Boolean,
      /** A household card lies over every screen. */
      val card: Boolean,
  )

  private val waiting = AtomicBoolean()

  /** True when the press may go on: no dream of ours was up, or it has made way. */
  suspend fun madeWay(): Boolean {
    if (waiting.get()) return no(RoomLookRefusal.ALREADY_RUNNING.code)
    if (!screen.dreaming()) return true
    if (!waiting.compareAndSet(false, true)) return no(RoomLookRefusal.ALREADY_RUNNING.code)
    try {
      screen.refusal()?.let { return no(it.code) }
      if (!screen.handOver()) return no(STAYS)
      return awaitReady() || no(TOO_LATE)
    } finally {
      waiting.set(false)
    }
  }

  private suspend fun awaitReady(): Boolean {
    val untilMs = nowMs() + WAIT_MS
    var ready = false
    try {
      ready = screen.ready()
      while (!ready && nowMs() < untilMs) {
        pause(POLL_MS)
        ready = screen.ready()
      }
      return ready
    } finally {
      if (!ready) withContext(NonCancellable) { screen.giveUp() }
    }
  }

  private fun no(code: String): Boolean {
    log(code)
    return false
  }

  companion object {
    const val WAIT_MS = 3_000L
    const val POLL_MS = 50L
    const val STAYS = "screensaver_stays"
    const val TOO_LATE = "screensaver_too_late"

    /** Before the handover: nothing else has the screen, and what lies under the dream may be covered. */
    internal fun clear(view: View, homeFree: () -> Boolean): Boolean =
        mayCoverBelow(view.screen, homeFree) && !view.owned && !view.card

    /** After it: the dream is gone, also by Android's own word, and people see the photo screen with nothing over it. */
    internal fun arrived(view: View): Boolean = !view.dreamWindow && !view.dreamReported &&
        view.screen == PhotoFramePreviewActivity::class.java && !view.finishing && view.focused && !view.owned && !view.card

    /**
     * The screen of ours under the dream, which stays resumed there. The photo screen will cover it, so it must be one a
     * press may cover ([RoomLookFront.MAY_COVER]). None: another app is below, as in any handover.
     */
    internal fun mayCoverBelow(below: Class<out Activity>?, homeFree: () -> Boolean): Boolean =
        below == null || RoomLookFront.mayCover(below, homeFree)
  }
}

/** The running app, for [RoomLookOverDream]. */
internal class RoomLookDreamScreen(context: Context, private val gate: RoomLookGate) : RoomLookOverDream.Screen {
  private val app = context.applicationContext

  override suspend fun dreaming(): Boolean = withContext(Dispatchers.Main) { ImmortalDreamNavigation.showing() != null }

  /** Every check of a press but two: that a dream is up, and that the photo screen isn't in front yet. */
  override suspend fun refusal(): RoomLookRefusal? {
    val (free, brightness) = withContext(Dispatchers.Main) {
      RoomLookOverDream.clear(view(), RoomLookHome::free) to
          (ImmortalDreamNavigation.showing()?.windowBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
    }
    val facts = RoomLookFactsReader(RoomLookUnderDream(RoomLookAndroidSource(app)), { free }, { brightness }).read()
    return RoomLookOnPress.wouldRefuse(gate, RoomLookStore.now(app), facts, CallInPerson.confirmed(System.currentTimeMillis()))
  }

  override suspend fun handOver(): Boolean =
      withContext(Dispatchers.Main) { ImmortalDreamNavigation.showing()?.handOverForPress() == true }

  override suspend fun ready(): Boolean = withContext(Dispatchers.Main) { RoomLookOverDream.arrived(view()) }

  /** Main thread. */
  private fun view(): RoomLookOverDream.View {
    val front = OwnActivityResumes.front()
    return RoomLookOverDream.View(
        dreamWindow = ImmortalDreamNavigation.showing() != null,
        dreamReported = HearthpaneWake.dreaming(),
        screen = front?.javaClass,
        finishing = front?.isFinishing == true,
        focused = front?.hasWindowFocus() == true,
        owned = ScreenOwner.ownsScreen(),
        card = RoomLookCover.household.showing())
  }

  override suspend fun giveUp() {
    withContext(Dispatchers.Main) { ImmortalDreamNavigation.showing()?.giveUpHandover() }
  }
}

/** [source] without the dream, which is about to go. The screen still has to be on. */
internal class RoomLookUnderDream(source: RoomLookSource) : RoomLookSource by source {
  override fun dreaming(): Boolean = false
}
