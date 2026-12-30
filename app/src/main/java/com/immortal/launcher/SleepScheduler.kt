/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.util.Calendar

/**
 * Immortal's screen-off model, in one place. The Portal has several ways the screen can go
 * dark; this is the map so they stop fighting each other. Two distinct concerns:
 *
 *  1. **Whether the photo frame *holds* the screen on** — [DreamPolicy.holdScreenOn], keyed on
 *     [FrameMode] (presence vs always-on) and, on the Portal Go, the battery saver. This decides
 *     if the frame pins the display or hands control back to the Portal's own presence policy.
 *     It does not actively turn the screen off; it just stops keeping it on.
 *
 *  2. **Actively turning the screen off** — the two presence-free features below, both via
 *     AlarmManager + [ScreenControl.sleep] (device-admin `lockNow`). A manual Home-Assistant
 *     command ([MqttPublisher]) is the third caller of [ScreenControl.sleep]; it shares the same
 *     primitive but isn't scheduled here.
 *
 * The two scheduled features (both off by default — see [ScreensaverConfig]):
 *  - **Idle timeout**: turn the screen off after the screensaver has run N minutes with no
 *    interaction. Armed when the screensaver starts, cancelled when the user returns to Immortal,
 *    so it measures one continuous idle session.
 *  - **Overnight window**: between two times each night the window either goes dark (screen off)
 *    or shows a dimmed flip **night clock** ([ScreensaverConfig.overnightNightClock]). The
 *    window-start alarm enters that rest state and suppresses the auto screensaver for the window.
 *    Crucially it is **not** a re-lock loop: a deliberate wake hands the user the device for a
 *    full, touch-renewed session, and it only returns to the rest state once they're genuinely
 *    idle. It must never trap the user — it's their device.
 *
 * This object is the single owner of all of the above. Activities and the alarm receiver don't
 * implement policy; they just report events ([onScreensaverStarted], [onReturnedToLauncher],
 * [onInteraction], [onLeftLauncher], [onWindowStart], [onWindowEnd], [onIdleElapsed]) and this
 * decides what the screen does. The night-session timer that used to live in [HomeActivity] is
 * owned here too.
 */
object SleepScheduler {
  private const val TAG = "ImmortalSleep"

  // How long a deliberate overnight wake keeps the screen on (renewed on each touch). Matches the
  // user's daytime idle timeout when set, else a generous default — so a 3am pickup behaves like
  // any idle device instead of snapping back to the rest state.
  private const val OVERNIGHT_SESSION_DEFAULT_MS = 5L * 60_000

  // How recently a real user wake (USER_PRESENT / a touch) must have happened for a redream landing
  // inside the dark window to be read as "the user woke the device" rather than a stray dream cycle
  // (issue #138). Covers the brief race where the dream-stop broadcast beats USER_PRESENT.

  // The renewable overnight "you have the device" session, owned here (was HomeActivity's Handler).
  // Lazy so loading this object (e.g. for the pure inWindow tests) doesn't touch the main Looper.
  private val main by lazy { Handler(Looper.getMainLooper()) }
  @Volatile private var nightSessionActive = false
  @Volatile private var nightSessionCtx: Context? = null
  // When the user last unambiguously woke/touched the device (USER_PRESENT or a launcher touch).
  @Volatile private var lastUserWakeAt = 0L
  /**
   * The dark window put the panel off and nothing has lit it since. Memory only: a process restarted inside the
   * window enters the rest state again ([applyOvernightNow]), which sets it again.
   */
  @Volatile private var darkByWindow = false
  private val nightSessionElapsed = Runnable {
    nightSessionActive = false
    nightSessionCtx?.let { if (isOvernightNow(it)) enterOvernightRest(it) }
  }

  /** The window as last applied, so a clock change acts only when it moved the Portal into or out of it. */
  @Volatile private var insideWindow = false

  /** A sleep timer that runs out during an alarm, a call or an intercom session tries again this much later. */
  private const val WAKING_RETRY_MS = 5 * 60_000L
  /** After half an hour of that it is dropped: a baby monitor can run all night, and a dark screen at breakfast helps nobody. */
  internal const val MAX_SLEEP_TIMER_RETRIES = 6
  @Volatile private var sleepTimerRetries = 0
  /** The sleep timer has waited for a call. Whoever took it may still be here afterwards. */
  @Volatile private var sleepTimerAfterCall = false
  /** People talked on that call, and the timer hasn't asked since it ended. */
  @Volatile private var sleepTimerTalked = false
  /** [CallInProgress.lastConnected] when the timer last asked; another one now is a call answered since. */
  @Volatile private var sleepTimerLastConnected: String? = null

  /**
   * Turning the screen off ends a call, so it waits for one, but no longer than this: by then the call state is stuck.
   * A connected Hearthpane call has no such limit ([CallInProgress.connected]).
   */
  internal const val MAX_CALL_WAIT_MS = 2 * 60 * 60_000L
  /** A call that isn't Hearthpane's has no id; asked about after a longer gap than this, it is taken for a new one. */
  private const val CALL_GAP_MS = 3 * WAKING_RETRY_MS
  private const val OTHER_CALL = "other"
  private class CallWait(val call: String, val sinceMs: Long, val askedMs: Long)
  /** The call something is waiting for, also after [MAX_CALL_WAIT_MS]; null once there is no call. */
  @Volatile private var callWait: CallWait? = null
  /** The night was put off for a call and hasn't begun yet; leaving Home for an app stops the retry, not this. */
  @Volatile private var nightOwed = false
  /** The armed idle alarm is a retry because of a call, not a frame's own count. */
  @Volatile private var idleWaitsForCall = false
  private const val TIMER_PREFS = "immortal_sleep_timer"
  private const val KEY_TIMER_ENDS = "ends_at"

  const val ACTION_IDLE = "com.immortal.launcher.SLEEP_IDLE"
  const val ACTION_SLEEP_TIMER = "com.immortal.launcher.SLEEP_TIMER"
  const val ACTION_OVERNIGHT_START = "com.immortal.launcher.OVERNIGHT_START"
  const val ACTION_OVERNIGHT_END = "com.immortal.launcher.OVERNIGHT_END"

  private const val RC_IDLE = 1001
  private const val RC_SLEEP_TIMER = 1004
  private const val RC_OVERNIGHT_START = 1002
  private const val RC_OVERNIGHT_END = 1003

  private fun alarms(c: Context) = c.getSystemService(AlarmManager::class.java)

  private fun pi(c: Context, action: String, rc: Int, create: Boolean): PendingIntent? {
    val flags =
        (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE) or
            PendingIntent.FLAG_IMMUTABLE
    return PendingIntent.getBroadcast(
        c, rc, Intent(c, SleepReceiver::class.java).setAction(action), flags)
  }

  private fun setAlarm(c: Context, atMs: Long, action: String, rc: Int, alarmType: Int = AlarmManager.RTC_WAKEUP) {
    val p = pi(c, action, rc, create = true) ?: return
    runCatching { alarms(c).setExactAndAllowWhileIdle(alarmType, atMs, p) }
        .onFailure {
          // No exact-alarm permission: an inexact alarm is fine for these features.
          runCatching { alarms(c).setAndAllowWhileIdle(alarmType, atMs, p) }
        }
  }

  private fun cancel(c: Context, action: String, rc: Int) {
    pi(c, action, rc, create = false)?.let { alarms(c).cancel(it); it.cancel() }
  }

  // ----- events from the app -------------------------------------------------

  /** A screensaver session began: start the daytime idle screen-off countdown if enabled. */
  fun onScreensaverStarted(context: Context) {
    val cfg = ScreensaverConfig.load(context)
    if (!cfg.enabled || !cfg.idleSleepOn) return
    if (!idleWaitsForCall && idleCounting(context)) return // already counting
    idleWaitsForCall = false
    val at = SleepElapsedTiming.idleDeadline(cfg.idleSleepMin)
    setAlarm(context, at, ACTION_IDLE, RC_IDLE, SleepElapsedTiming.IDLE_ALARM_TYPE)
    Log.i(TAG, "idle sleep armed for ${cfg.idleSleepMin} min")
  }

  /**
   * The user is back on Immortal's launcher. The idle screen-off session is over; and inside the
   * overnight window, give them the device — arm a full, touch-renewed session after which the
   * screen returns to its overnight rest state (dark or the night clock). Never an instant re-lock.
   */
  fun onReturnedToLauncher(context: Context) {
    cancelIdle(context)
    if (isOvernightNow(context)) {
      startNightSession(context)
    } else {
      nightSessionActive = false
      main.removeCallbacks(nightSessionElapsed)
    }
  }

  /**
   * A real user wake or touch (USER_PRESENT, or a launcher touch). Renews the overnight session so
   * interaction keeps the screen up — and, crucially, *starts* one if we're inside the dark
   * overnight window with none active yet. Without that start, a deliberate 3am tap wakes the
   * screen and a racing redream immediately reblanks it (issue #138), because nothing had handed
   * the user the device. The timestamp also lets [handleRedreamDuringOvernight] recognise a wake
   * whose USER_PRESENT lands just after the dream-stop.
   */
  fun onInteraction(context: Context) {
    PresenceHub.onTouched(context)
    lastUserWakeAt = SleepElapsedTiming.clockTime()
    if (nightSessionActive) {
      main.removeCallbacks(nightSessionElapsed)
      main.postDelayed(nightSessionElapsed, overnightSessionMs(context))
    } else if (isOvernightNow(context)) {
      startNightSession(context)
    }
  }

  /**
   * The panel lit, whoever did it: if it goes dark again, that is no longer the window's doing. The idle screen-off and
   * the sleep timer switched the screensaver off; with an app in front nothing else would switch it back on.
   */
  fun onScreenOn(context: Context) {
    if (!isInteractive(context)) return
    darkByWindow = false
    SettingsGuard.reaffirmScreensaver(context) // stays off inside the window, or when the user turned it off
  }

  /**
   * The panel went off. If a call put the night off and an app then dropped the retry, nobody is using that app any
   * more, so the night begins now. While the app keeps the screen on, it is left alone. Once per night put off.
   */
  fun onScreenOff(context: Context) {
    if (!nightOwed || nightSessionActive || isInteractive(context)) return // a session has its own timer
    if (isOvernightNow(context)) enterOvernightRest(context) else nightOwed = false
  }

  /** Puts the panel off for the dark overnight window. */
  internal fun darkenForWindow(context: Context) {
    if (ScreenOwner.interrupting() != null) return
    if (callFirst(context)) {
      restAfterCall(context)
      return
    }
    darkByWindow = ScreenControl.sleep(context)
  }

  /** elapsedRealtime of the last real user wake or launcher touch, or 0 when none this process. */
  fun lastInteractionElapsedMs(): Long = lastUserWakeAt

  /**
   * The photo frame is in front and the panel is lit (again). By day this starts the idle countdown afresh, since the
   * last one may already have fired. In the dark window it hands over the device for one session, so a touch at 3am
   * doesn't leave the photos lit until morning.
   */
  fun onFrameLit(context: Context) {
    if (ScreenOwner.interrupting() != null || !isInteractive(context)) return
    if (!isOvernightNow(context)) {
      SettingsGuard.reaffirmScreensaver(context) // the idle screen-off switched the system Dream off
      onScreensaverStarted(context)
    } else if (!ScreensaverConfig.load(context).overnightNightClock && !nightSessionActive) startNightSession(context)
  }

  // What an alarm, the sunrise light or a critical alert interrupted, so its end can put the right thing back.
  private var interrupted = false
  private var attendedSoFar = false
  private var inUseAtNight = false
  private var restWaits = false
  private var morningWaits = false
  private var idleWaits = false

  /**
   * An alarm, the sunrise light or a critical alert begins ([ScreenOwner.interrupting] is already set, the panel not
   * yet lit): no countdown from before may turn the screen off under it.
   */
  fun onWakingStarted(context: Context) {
    val lit = isInteractive(context)
    val frameUp = frameUp()
    // Counting, or already off by that count: either way it starts over afterwards.
    if (idleCounting(context) || (!lit && frameUp)) idleWaits = true
    cancelIdle(context)
    if (interrupted) return // a second one joined; what the first one interrupted still stands
    interrupted = true
    inUseAtNight = lit && !darkByWindow && isOvernightNow(context) && !ScreensaverConfig.load(context).overnightNightClock
  }

  /**
   * One of them is over ([attended]: somebody answered it). After the last one the state of this moment is applied.
   * Inside the overnight window: a session for whoever answered, else its rest state, unless the screen was simply in
   * use before. After a window that ended meanwhile with nobody there: the morning frame.
   */
  fun onWakingEnded(context: Context, attended: Boolean) {
    attendedSoFar = attendedSoFar || attended
    if (ScreenOwner.interrupting() != null) return
    val someone = attendedSoFar
    val leaveInUse = inUseAtNight && !restWaits
    val morning = morningWaits
    val idle = idleWaits
    interrupted = false; attendedSoFar = false; inUseAtNight = false
    restWaits = false; morningWaits = false; idleWaits = false
    when {
      isOvernightNow(context) -> when {
        someone -> startNightSession(context)
        !leaveInUse -> enterOvernightRest(context)
      }
      morning && !someone && wouldWakeADarkPanel(context, callActive(context)) -> wakeFrame(context)
      idle -> onFrameLit(context)
    }
  }

  private fun wouldWakeADarkPanel(context: Context, ownedElsewhere: Boolean): Boolean = OvernightEnd.wakesPanel(
      overnightEndFacts(context).copy(screenInteractive = false, screenOwnedElsewhere = ownedElsewhere))

  private fun callActive(context: Context): Boolean = CallInProgress.id != null || RoutineScheduler.inCall(context) ||
      // A handoff left over from last evening is not a call: it must not keep the panel black.
      (DreamPolicy.inStockHandoff && !DreamPolicy.bridgeIsStale(DreamPolicy.bridgeAt, System.currentTimeMillis()))

  /**
   * Whether a call that is ringing or running comes before turning the screen off. After [MAX_CALL_WAIT_MS] of waiting
   * for the same call it no longer does, so a call state that got stuck can't keep the screen on all night. Another
   * app's call counts by its audio, or by a handoff to Meta's own home, whose calls don't all set the audio mode. Any
   * other handoff doesn't: "Hey Jarvis" over an app leaves one behind with no call at all.
   */
  private fun callFirst(context: Context): Boolean {
    val call = CallInProgress.id ?: if (RoutineScheduler.inCall(context) || inMetaHome()) OTHER_CALL else null
    if (call == null) {
      callWait = null
      return false
    }
    val now = SleepElapsedTiming.clockTime()
    val before = callWait?.takeIf { it.call == call && (call != OTHER_CALL || now - it.askedMs in 0..CALL_GAP_MS) }
    val since = before?.sinceMs ?: now
    callWait = CallWait(call, since, now)
    val first = CallInProgress.connected || now - since < MAX_CALL_WAIT_MS
    Log.i(TAG, if (first) "screen-off waits: a call is on" else "screen-off waited long enough for a call")
    return first
  }

  private fun inMetaHome(): Boolean = DreamPolicy.inStockHandoff && DreamPolicy.portalHomeHandoff &&
      !DreamPolicy.bridgeIsStale(DreamPolicy.bridgeAt, System.currentTimeMillis())

  /** An incoming call is about to take the screen from the frame: its idle countdown must not end the call. */
  fun onCallShown(context: Context) {
    if (idleCounting(context)) idleAfterCall(context)
  }

  private fun idleAfterCall(context: Context) {
    idleWaitsForCall = true
    setAlarm(context, SleepElapsedTiming.clockTime() + WAKING_RETRY_MS, ACTION_IDLE, RC_IDLE, SleepElapsedTiming.IDLE_ALARM_TYPE)
  }

  private fun idleCounting(context: Context): Boolean = pi(context, ACTION_IDLE, RC_IDLE, create = false) != null

  private fun frameUp(): Boolean = ImmortalDreamNavigation.hasOwnedSurface() || ScreensaverOverlayState.shown

  /** The launcher is no longer foreground: drop any pending overnight re-sleep. */
  fun onLeftLauncher() {
    nightSessionActive = false
    main.removeCallbacks(nightSessionElapsed)
  }

  /** The frame made way for an app: the ambient idle session ends without launching Home. */
  internal fun onReturnedToApp(context: Context) {
    onFrameOver(context)
    onLeftLauncher()
  }

  /** The frame is gone and nothing brings it back. A count that waits for a call stays: it ends itself after the call. */
  internal fun onFrameOver(context: Context) {
    if (!idleWaitsForCall) cancelIdle(context)
  }

  /** The daytime idle alarm fired: turn the system Dream off so it can't re-light, then blank. */
  fun onIdleElapsed(context: Context) {
    val afterCall = idleWaitsForCall
    cancelIdle(context) // a delivered alarm's PendingIntent lives on and would read as "already counting" for ever
    if (ScreenOwner.interrupting() != null) { idleWaits = true; return }
    val cfg = ScreensaverConfig.load(context)
    if (!cfg.enabled || !cfg.idleSleepOn) return
    if (callFirst(context)) {
      idleAfterCall(context)
      return
    }
    // The call is over and took the frame's place: someone is here, and the next frame starts its own count.
    if (afterCall && callWait == null && !frameUp()) return
    SettingsGuard.setSystemScreensaverEnabled(context, false)
    ScreenControl.sleep(context)
  }

  private fun cancelIdle(context: Context) {
    idleWaitsForCall = false
    cancel(context, ACTION_IDLE, RC_IDLE)
  }

  private fun overnightSessionMs(context: Context): Long {
    val cfg = ScreensaverConfig.load(context)
    return if (cfg.idleSleepOn) cfg.idleSleepMin * 60_000L else OVERNIGHT_SESSION_DEFAULT_MS
  }

  private fun startNightSession(context: Context, lengthMs: Long = overnightSessionMs(context)) {
    main.removeCallbacks(nightSessionElapsed)
    nightSessionCtx = context.applicationContext
    nightSessionActive = true
    main.postDelayed(nightSessionElapsed, lengthMs)
  }

  // ----- one-shot sleep timer ------------------------------------------------

  /**
   * Wall-clock time the armed sleep timer fires, or 0 when none is armed. This process's own
   * record (the alarm itself is not queryable), so a Settings countdown survives page switches.
   */
  @Volatile var sleepTimerEndsAtMs: Long = 0L
    private set

  private fun setSleepTimerEnd(context: Context, atMs: Long) {
    sleepTimerEndsAtMs = atMs
    context.getSharedPreferences(TIMER_PREFS, Context.MODE_PRIVATE)?.edit()?.putLong(KEY_TIMER_ENDS, atMs)?.apply()
  }

  /** App start: a timer armed before a restart is still shown as running, and survives a reboot. */
  fun restoreSleepTimer(context: Context, nowMs: Long = System.currentTimeMillis()) {
    val at = context.getSharedPreferences(TIMER_PREFS, Context.MODE_PRIVATE)?.getLong(KEY_TIMER_ENDS, 0L) ?: 0L
    val longest = ScreensaverConfig.clampSleepTimer(Int.MAX_VALUE) * 60_000L
    if (at <= nowMs || at - nowMs > longest) return
    sleepTimerEndsAtMs = at
    setAlarm(context, at, ACTION_SLEEP_TIMER, RC_SLEEP_TIMER)
  }

  /** Arm a one-shot sleep timer. */
  fun armSleepTimer(context: Context) {
    val cfg = ScreensaverConfig.load(context)
    if (!cfg.sleepTimerEnabled) {
      cancelSleepTimer(context)
      return
    }
    val minutes = ScreensaverConfig.clampSleepTimer(cfg.sleepTimerMin)
    val at = System.currentTimeMillis() + minutes * 60_000L
    sleepTimerStartsOver()
    setAlarm(context, at, ACTION_SLEEP_TIMER, RC_SLEEP_TIMER)
    setSleepTimerEnd(context, at)
    Log.i(TAG, "sleep timer armed for $minutes min")
  }

  /** Cancel the one-shot sleep timer. */
  fun cancelSleepTimer(context: Context) {
    sleepTimerStartsOver()
    setSleepTimerEnd(context, 0L)
    cancel(context, ACTION_SLEEP_TIMER, RC_SLEEP_TIMER)
  }

  /** An explicitly started timer expired; disabled timers stay harmless after cancellation. */
  fun onSleepTimerElapsed(context: Context) {
    setSleepTimerEnd(context, 0L)
    val cfg = ScreensaverConfig.load(context)
    if (!cfg.sleepTimerEnabled) return
    // Screen-off would stop the intercom page, and a baby monitor with it.
    if (ScreenOwner.interrupting() != null || LanAudioSessions.anyLive) {
      if (++sleepTimerRetries > MAX_SLEEP_TIMER_RETRIES) {
        sleepTimerStartsOver()
        Log.i(TAG, "sleep timer dropped: the Portal stayed in use long after it ran out")
        return
      }
      retrySleepTimer(context)
      return
    }
    if (callFirst(context)) { // has its own limit, after which the screen does go off
      val waited = sleepTimerAfterCall
      sleepTimerAfterCall = true
      sleepTimerTalked = talking(context) || (waited && answeredSinceAsked())
      sleepTimerLastConnected = CallInProgress.lastConnected
      retrySleepTimer(context)
      return
    }
    if (inUseAfterCall()) {
      Log.i(TAG, "sleep timer waits: the Portal is in use after a call")
      retrySleepTimer(context)
      return
    }
    sleepTimerStartsOver()
    sleepNow(context, pauseAudio = cfg.pauseAudioOnSleep, closeApp = cfg.closeAppOnSleep)
  }

  /**
   * The call the sleep timer waited for is over: once more for whoever talked on it, since hanging up isn't seen as a
   * touch, then for as long as Home or the frame is touched. A call state that got stuck gets neither.
   */
  private fun inUseAfterCall(): Boolean {
    if (!sleepTimerAfterCall || callWait != null) return false
    val talked = sleepTimerTalked || answeredSinceAsked()
    sleepTimerTalked = false
    sleepTimerLastConnected = CallInProgress.lastConnected
    return talked || (lastUserWakeAt > 0L && SleepElapsedTiming.clockTime() - lastUserWakeAt in 0 until WAKING_RETRY_MS)
  }

  private fun answeredSinceAsked(): Boolean = CallInProgress.lastConnected != sleepTimerLastConnected

  /** On our call only once it is connected; another app's call is known by the audio mode alone, and its ring isn't one. */
  private fun talking(context: Context): Boolean {
    if (CallInProgress.id != null) return CallInProgress.connected
    val mode = runCatching { context.getSystemService(AudioManager::class.java)?.mode }.getOrNull()
    return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
  }

  private fun sleepTimerStartsOver() {
    sleepTimerRetries = 0
    sleepTimerAfterCall = false
    sleepTimerTalked = false
  }

  private fun retrySleepTimer(context: Context) {
    val at = System.currentTimeMillis() + WAKING_RETRY_MS
    setAlarm(context, at, ACTION_SLEEP_TIMER, RC_SLEEP_TIMER)
    setSleepTimerEnd(context, at)
  }

  // ----- overnight window ----------------------------------------------------

  /** The Overnight rows are hidden while the photo frame is off, so nothing may run behind them. */
  internal fun runsOvernight(cfg: ScreensaverConfig.Settings): Boolean = cfg.enabled && cfg.overnightEnabled

  fun isOvernightNow(context: Context): Boolean {
    val cfg = ScreensaverConfig.load(context)
    if (!runsOvernight(cfg)) return false
    return inWindow(nowMinuteOfDay(), cfg.overnightStartMin, cfg.overnightEndMin)
  }

  /** Pure (unit-tested): is [now] inside the [start,end) window, handling wrap past midnight? */
  fun inWindow(now: Int, start: Int, end: Int): Boolean =
      if (start == end) false
      else if (start < end) now in start until end
      else now >= start || now < end // wraps midnight

  /** What a would-be photo-frame redream should do when it happens inside the overnight window. */
  internal enum class OvernightRedream {
    /** Not in the window (or night-clock mode): let the normal frame relaunch proceed. */
    RELAUNCH,
    /** The user deliberately woke the device (a session is live, or one just started): leave it. */
    LEAVE,
    /** Dark window, no user around: re-blank directly, without launching an Activity. */
    REBLANK,
  }

  /**
   * Pure (unit-tested) decision for [handleRedreamDuringOvernight]. Two things must both hold:
   *
   *  - A *stray* dream stop inside the dark window must not relaunch [PhotoFramePreviewActivity]:
   *    launching an Activity wakes the screen, and the activity then immediately blanks it again —
   *    a brief flash every time a sibling/system dream cycles overnight (issue #73). So with no
   *    user around we [REBLANK] in place. Night-clock mode still relaunches, because there the
   *    frame *is* the dimmed clock the window is meant to show.
   *  - A *deliberate* dark-window wake must NOT be reblanked (issue #138). Every redream that
   *    reaches here is already `interactive` (that is what makes the verdict REDREAM), so
   *    interactivity alone can't tell a real wake from a stray cycle. [userWokeRecently] — a real
   *    USER_PRESENT/touch within [SleepElapsedTiming.USER_WAKE_GRACE_MS] — is the signal that distinguishes them, and
   *    it means [LEAVE] (the caller then starts the renewable session).
   */
  internal fun classifyOvernightRedream(
      inWindow: Boolean,
      nightSessionActive: Boolean,
      nightClock: Boolean,
      userWokeRecently: Boolean = false,
  ): OvernightRedream =
      when {
        !inWindow -> OvernightRedream.RELAUNCH
        nightSessionActive -> OvernightRedream.LEAVE
        nightClock -> OvernightRedream.RELAUNCH
        userWokeRecently -> OvernightRedream.LEAVE
        else -> OvernightRedream.REBLANK
      }

  internal enum class OvernightApply {
    /** Outside the overnight window: scheduling is enough. */
    LEAVE,
    /** Inside the window and already interactive: give the user a renewable session. */
    START_SESSION,
    /** Inside the window with no active user: enter the dark/clock rest state now. */
    REST,
  }

  internal fun classifyOvernightApply(inWindow: Boolean, interactive: Boolean): OvernightApply =
      when {
        !inWindow -> OvernightApply.LEAVE
        interactive -> OvernightApply.START_SESSION
        else -> OvernightApply.REST
      }

  /**
   * Called from [DreamPolicy.onImmortalDreamingStopped] before it would relaunch the photo frame. Returns
   * true if the overnight window owns the screen and the caller must NOT relaunch (we either left a
   * live session alone, or re-blanked the dark window in place). Returns false to allow the normal
   * relaunch (outside the window, or night-clock mode where the relaunch renders the clock).
   */
  fun handleRedreamDuringOvernight(context: Context): Boolean {
    val userWokeRecently = SleepElapsedTiming.recentlyWoken(lastUserWakeAt)
    val decision =
        classifyOvernightRedream(
            inWindow = isOvernightNow(context),
            nightSessionActive = nightSessionActive,
            nightClock = ScreensaverConfig.load(context).overnightNightClock,
            userWokeRecently = userWokeRecently,
        )
    return when (decision) {
      OvernightRedream.RELAUNCH -> false
      OvernightRedream.LEAVE -> {
        // A deliberate dark-window wake whose USER_PRESENT raced behind this dream-stop: start the
        // renewable session now so the screen returns to rest after idle instead of staying lit.
        // A no-op when a session is already active (the other LEAVE case).
        if (!nightSessionActive) startNightSession(context)
        true
      }
      OvernightRedream.REBLANK -> {
        // Keep the system Dream suppressed for the window, then blank without an Activity launch
        // (no flash). Mirrors enterOvernightRest's dark path minus the screen-on round-trip.
        SettingsGuard.setSystemScreensaverEnabled(context, false)
        darkenForWindow(context)
        true
      }
    }
  }

  /** (Re)schedule the daily start/end alarms, or clear them if disabled. */
  fun scheduleOvernight(context: Context) {
    val cfg = ScreensaverConfig.load(context)
    if (!runsOvernight(cfg)) {
      cancel(context, ACTION_OVERNIGHT_START, RC_OVERNIGHT_START)
      cancel(context, ACTION_OVERNIGHT_END, RC_OVERNIGHT_END)
      return
    }
    setAlarm(context, nextOccurrence(cfg.overnightStartMin), ACTION_OVERNIGHT_START, RC_OVERNIGHT_START)
    setAlarm(context, nextOccurrence(cfg.overnightEndMin), ACTION_OVERNIGHT_END, RC_OVERNIGHT_END)
    Log.i(TAG, "overnight scheduled ${cfg.overnightStartMin}→${cfg.overnightEndMin}")
  }

  fun sleepNow(context: Context, pauseAudio: Boolean = true, closeApp: Boolean = true) {
    if (pauseAudio) pauseAudio(context)
    if (closeApp) closeCurrentApp(context)
    SettingsGuard.setSystemScreensaverEnabled(context, false)
    ScreenControl.sleep(context)
  }

  /** Apply the right state immediately (on boot, app start, or a settings change). */
  fun applyOvernightNow(context: Context) {
    scheduleOvernight(context)
    insideWindow = isOvernightNow(context)
    when (classifyOvernightApply(inWindow = insideWindow, interactive = isInteractive(context))) {
      OvernightApply.LEAVE -> {
        val dark = darkByWindow
        darkByWindow = false
        // Read the rest only when it matters: this also runs at every app start.
        if (dark && OvernightEnd.wakesPanelAfterChange(overnightEndFacts(context), dark)) wakeFrame(context)
      }
      OvernightApply.START_SESSION -> {
        SettingsGuard.reaffirmScreensaver(context)
        startNightSession(context)
      }
      OvernightApply.REST -> enterOvernightRest(context)
    }
  }

  /** The window-start alarm fired: enter the rest state and arm tomorrow's alarms. */
  fun onWindowStart(context: Context) {
    Log.i(TAG, "overnight start")
    scheduleOvernight(context)
    insideWindow = isOvernightNow(context)
    // Armed before the window was turned off or moved, or the clock changed: no longer the start.
    if (insideWindow) enterOvernightRest(context)
  }

  /** The time or time zone changed: arm the new instants, and act only if that moved us into or out of the window. */
  fun onClockChanged(context: Context) {
    val was = insideWindow
    scheduleOvernight(context)
    insideWindow = isOvernightNow(context)
    when {
      insideWindow && !was -> enterOvernightRest(context)
      was && !insideWindow -> onWindowEnd(context)
    }
  }

  /**
   * The window-end alarm fired: restore the screensaver per the user's setting, re-arm tomorrow. The dark window put
   * the panel off itself, and restoring the setting doesn't light it, so an Always-on Portal is woken back onto its
   * frame here ([OvernightEnd]).
   */
  fun onWindowEnd(context: Context) {
    Log.i(TAG, "overnight end → restore screensaver")
    SettingsGuard.reaffirmScreensaver(context)
    scheduleOvernight(context)
    insideWindow = isOvernightNow(context)
    if (insideWindow) return // moved, or the clock changed: the window still owns the panel
    darkByWindow = false
    if (ScreenOwner.interrupting() != null) {
      restWaits = false
      morningWaits = !inUseAtNight && wouldWakeADarkPanel(context, ownedElsewhere = false) // onWakingEnded applies it
      return
    }
    if (OvernightEnd.wakesPanel(overnightEndFacts(context))) wakeFrame(context)
  }

  private fun wakeFrame(context: Context) {
    Log.i(TAG, "overnight over → wake the always-on frame")
    ScreenControl.wake(context)
    launchFrame(context, "morning frame", dismissApp = true)
  }

  private fun overnightEndFacts(context: Context): OvernightEnd.Facts {
    val cfg = ScreensaverConfig.load(context)
    return OvernightEnd.Facts(
        screensaverEnabled = cfg.enabled,
        overnightEnabled = cfg.overnightEnabled,
        inWindow = isOvernightNow(context),
        nightClock = cfg.overnightNightClock,
        frameHoldsScreen = DreamPolicy.holdScreenOn(cfg.presenceMode, DreamPolicy.hasBattery(context),
            cfg.batterySaver, DreamPolicy.isPowered(context)),
        screenInteractive = isInteractive(context),
        screenOwnedElsewhere = ScreenOwner.ownsScreen() || callActive(context),
    )
  }

  /** Whether the rest state may begin (pure): an alarm, the wake light or a critical alert first, then a running intercom or call. */
  internal enum class RestNow { WAKING_FIRST, INTERCOM_FIRST, CALL_FIRST, REST }

  internal fun classifyRest(waking: Boolean, intercomLive: Boolean, callLive: Boolean = false): RestNow = when {
    waking -> RestNow.WAKING_FIRST // its end asks again (onWakingEnded), so no second timer runs against it
    intercomLive -> RestNow.INTERCOM_FIRST
    callLive -> RestNow.CALL_FIRST
    else -> RestNow.REST
  }

  /**
   * Put the screen into the overnight rest state: a dimmed flip night clock, or dark. Either way
   * we force the system Dream off for the window first (so the stock dream can't re-light over us).
   */
  private fun enterOvernightRest(context: Context) {
    val interrupting = ScreenOwner.interrupting()
    val rest = classifyRest(interrupting != null, LanAudioSessions.anyLive, callLive = interrupting == null && callFirst(context))
    if (rest == RestNow.WAKING_FIRST) {
      restWaits = true
      Log.i(TAG, "overnight rest waits: ${interrupting?.log}") // onWakingEnded applies it
      return
    }
    SettingsGuard.reaffirmScreensaver(context) // inside the window this forces the system Dream off
    if (rest == RestNow.INTERCOM_FIRST) {
      // Dark or the night clock would stop the intercom page, and the sound with it. Ask again a session later.
      Log.i(TAG, "overnight rest waits: the intercom is in use")
      startNightSession(context)
      return
    }
    if (rest == RestNow.CALL_FIRST) {
      restAfterCall(context)
      return
    }
    nightOwed = false
    if (ScreensaverConfig.load(context).overnightNightClock) {
      cancelIdle(context) // the bedside clock stays up; no stray daytime idle alarm may blank it
      ScreenControl.wake(context) // the window may start while the screen is already off
      launchFrame(context, "night clock", dismissApp = false)
    } else {
      darkenForWindow(context)
    }
  }

  /** Dark or the night clock would hang up. Ask again a little later, so the night begins after the call. */
  private fun restAfterCall(context: Context) {
    nightOwed = true
    startNightSession(context, WAKING_RETRY_MS)
  }

  private fun pauseAudio(context: Context) {
    runCatching {
      val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
      am.dispatchMediaKeyEvent(
          android.view.KeyEvent(
              android.view.KeyEvent.ACTION_DOWN,
              android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
          )
      )
      am.dispatchMediaKeyEvent(
          android.view.KeyEvent(
              android.view.KeyEvent.ACTION_UP,
              android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
          )
      )
      Log.i(TAG, "media pause dispatched")
    }.onFailure { Log.w(TAG, "failed to dispatch media pause", it) }
  }

  private fun closeCurrentApp(context: Context) {
    try {
      val result = PinnedAppScreensaver.navigation {
        context.startActivity(Intent(context, HomeActivity::class.java)
            .setAction("com.immortal.launcher.CLOSE_CURRENT_APP").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
      }
      if (result.optBoolean("ok")) Log.i(TAG, "close-app intent sent")
      else Log.w(TAG, "close-app navigation not dispatched")
    } catch (_: PinnedCommandPending) {
      Log.i(TAG, "close-app navigation completion unconfirmed")
    } catch (e: Exception) {
      Log.w(TAG, "failed to send close-app intent", e)
    }
  }

  /**
   * Opens the frame Activity, which picks the night clock or the photos by the time. With a pinned app its host shows
   * the matching cover instead. [dismissApp]: a tap honours "open when dismissed", as on the screensaver.
   */
  private fun launchFrame(context: Context, what: String, dismissApp: Boolean) {
    try {
      val result = PinnedAppScreensaver.selectFrame {
        context.startActivity(Intent(context, PhotoFramePreviewActivity::class.java)
            .putExtra(PhotoFramePreviewActivity.EXTRA_LAUNCH_DISMISS_APP, dismissApp)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        true
      }
      if (!result.optBoolean("ok")) Log.w(TAG, "$what unavailable")
    } catch (_: PinnedCommandPending) {
      Log.i(TAG, "$what completion unconfirmed")
    } catch (e: Exception) {
      Log.w(TAG, "$what launch failed", e)
    }
  }

  private fun nowMinuteOfDay(): Int {
    val c = Calendar.getInstance()
    return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
  }

  private fun isInteractive(context: Context): Boolean =
      context.getSystemService(PowerManager::class.java)?.isInteractive == true

  private fun nextOccurrence(minuteOfDay: Int): Long = nextOvernightBoundary(minuteOfDay, Calendar.getInstance())

  /** Pure. On the alarms' own rule, so a daylight-saving gap today never shifts tomorrow's time. */
  internal fun nextOvernightBoundary(minuteOfDay: Int, from: Calendar): Long =
      checkNotNull(nextLocalAlarmTrigger(enabled = true, minuteOfDay / 60, minuteOfDay % 60, days = emptySet(), from))
}
