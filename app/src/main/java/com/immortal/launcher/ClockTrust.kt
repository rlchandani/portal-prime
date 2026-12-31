/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/**
 * After a power cut a Portal may start with a wrong clock, until the network sets it. Whether a timer saved before that
 * is over is decided only then ([SharedTimerStartup.decideAgain]). With no network the wait ends [WAIT_MS] after the
 * power came back and the clock is taken as it is; set later on, it is decided once more.
 */
internal object ClockTrust {
  /** Since the Portal was switched on. */
  const val WAIT_MS = 2 * 60_000L
  private const val TAG = "HearthpaneTimers"
  /** Far more than the decision takes; it lets go when done. */
  private const val AWAKE_MS = 10_000L

  /** The clock may still be wrong: saved timers neither ring nor end by it. An alarm asks [holds] instead. */
  @Volatile var waiting = false
    private set
  @Volatile private var jump: ClockJump? = null

  /** Main thread, once per process, before the saved timers are armed. */
  fun start(context: Context) {
    jump = ClockJump { SharedTimers.clock() - SystemClock.elapsedRealtime() }
    val elapsedMs = SystemClock.elapsedRealtime()
    waiting = elapsedMs < WAIT_MS
    if (!waiting) return
    val main = Handler(Looper.getMainLooper())
    val over = AlarmManager.OnAlarmListener { if (waiting) decide(context) }
    // Both: a handler stands still while the Portal sleeps, and an alarm may be accepted and never come.
    main.postDelayed({ over.onAlarm() }, WAIT_MS - elapsedMs)
    runCatching {
      context.getSystemService(AlarmManager::class.java).setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, WAIT_MS, "clock-trust", over, main)
    }.onFailure { Log.w(TAG, "clock alarm not armed", it) }
  }

  /** Whether a saved timer's alarm must wait. Past its time the wait ends here, should nothing else have ended it. */
  fun holds(context: Context): Boolean {
    if (!waiting) return false
    if (SystemClock.elapsedRealtime() < WAIT_MS) return true
    decide(context)
    return false
  }

  /** The usual small corrections later on decide nothing anew. */
  fun onClockChanged(context: Context, action: String?) {
    if (action != Intent.ACTION_TIME_CHANGED) return
    val jumped = jump?.jumped() == true
    if (waiting || jumped) decide(context)
  }

  private fun decide(context: Context) {
    waiting = false
    val app = context.applicationContext
    // Taken before the caller returns: Android may let the Portal sleep from then on, with no timer armed yet.
    val awake = stayAwake(app)
    EndedTimers.background {
      runCatching { SharedTimerStartup.decideAgain(app) }.onFailure { Log.w(TAG, "saved timers not looked at again", it) }
      runCatching { awake?.release() }
    }
  }

  private fun stayAwake(context: Context): PowerManager.WakeLock? = runCatching {
    context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "immortal:clock-trust").apply {
      setReferenceCounted(false)
      acquire(AWAKE_MS)
    }
  }.onFailure { Log.w(TAG, "no wake lock for the saved timers", it) }.getOrNull()
}
