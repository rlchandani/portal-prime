/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Hearthpane screen that is in front right now, for a request nobody at the Portal started. */
internal data class RoomLookFront(val inFront: Boolean, val brightness: Float) {
  companion object {
    /**
     * The only screens a press may cover. Any other may hold something a picture would destroy, such as an unsent video
     * message, so a new screen is refused until someone adds it here. The photos count only
     * in [PhotoFramePreviewActivity]: [PhotoDreamService], the system screensaver, has to hand over to it first
     * ([RoomLookOverDream]).
     */
    internal val MAY_COVER: Set<Class<out Activity>> = setOf(HomeActivity::class.java, PhotoFramePreviewActivity::class.java)

    private val NOBODY = RoomLookFront(false, WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)

    /**
     * Main thread. A screen with a dialog over it isn't in front, nor is one under a household card. A video, a routine
     * or an install question keeps the screen, and Home counts only with nothing open on it.
     */
    fun of(activity: Activity?): RoomLookFront {
      if (activity == null) return NOBODY
      val free = mayCover(activity.javaClass, RoomLookHome::free) && !activity.isFinishing && activity.hasWindowFocus() && !ScreenOwner.ownsScreen() &&
          !RoomLookCover.household.showing()
      return RoomLookFront(free, activity.window.attributes.screenBrightness)
    }

    internal fun mayCover(screen: Class<out Activity>, homeFree: () -> Boolean): Boolean =
        screen in MAY_COVER && (screen != HomeActivity::class.java || homeFree())
  }
}

/**
 * A press of the paired button, from [RoomLookListener] to [RoomLookActivity]. The gate decides; without its yes nothing
 * happens on the screen, and Home Assistant isn't told. Never wakes or brightens the Portal.
 */
internal class RoomLookOnPress(context: Context, private val gate: RoomLookGate, private val sender: RoomLookSender) {
  private val app = context.applicationContext
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val overDream = RoomLookOverDream(RoomLookDreamScreen(app, gate)) { Log.i(TAG, "room picture request: $it") }

  /** Any thread; returns at once. */
  fun pressed() {
    scope.launch {
      runCatching { answer() }.onFailure { Log.w(TAG, "room picture request failed: ${it.javaClass.simpleName}") }
    }
  }

  private suspend fun answer() {
    if (!overDream.madeWay()) return
    val front = withContext(Dispatchers.Main) { RoomLookFront.of(OwnActivityResumes.front()) }
    val facts = RoomLookFactsReader(RoomLookAndroidSource(app), { front.inFront }, { front.brightness }).read()
    when (val start = begin(gate, RoomLookStore.now(app), facts, CallInPerson.confirmed(System.currentTimeMillis()))) {
      is RoomLookStart.Refused -> Log.i(TAG, "room picture request: ${start.why.code}")
      is RoomLookStart.Go -> withContext(Dispatchers.Main) { open(RoomLookRequest(gate, start.ticket, sender::send)) }
    }
  }

  /** Main thread. Looks once more, as someone may have opened something meanwhile. Whatever goes wrong, the request is given back. */
  private fun open(ask: RoomLookAsk) {
    val from = OwnActivityResumes.front()
    if (from == null || !RoomLookFront.of(from).inFront) {
      Log.i(TAG, "room picture request: ${RoomLookRefusal.NOT_IN_FRONT.code}")
      return ask.finished()
    }
    RoomLookPass.shared.give(ask, SystemClock.elapsedRealtime())
    try {
      from.startActivity(Intent(from, RoomLookActivity::class.java))
    } catch (e: RuntimeException) {
      Log.w(TAG, "picture screen not started: ${e.javaClass.simpleName}")
      RoomLookPass.shared.drop()
    }
  }

  companion object {
    private const val TAG = "HearthpaneRoomLook"

    /**
     * [remoteQuiet] is [CallInPerson.confirmed]: while the phone remote drives this Portal, a press may be its tap on a
     * Home Assistant dashboard here. Such a press isn't counted either.
     */
    internal fun begin(gate: RoomLookGate, now: RoomLookMoment, facts: RoomLookFacts, remoteQuiet: Boolean): RoomLookStart =
        if (remoteQuiet) gate.begin(now, facts) else RoomLookStart.Refused(RoomLookRefusal.NEEDS_PERSON)

    /** What [begin] would answer, null for a yes; nothing is counted. */
    internal fun wouldRefuse(gate: RoomLookGate, now: RoomLookMoment, facts: RoomLookFacts, remoteQuiet: Boolean): RoomLookRefusal? =
        if (remoteQuiet) gate.wouldRefuse(now, facts) else RoomLookRefusal.NEEDS_PERSON
  }
}
