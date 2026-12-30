/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs

/**
 * After a power cut a Portal may start with a wrong clock. Until it is set, the others drop all it sends
 * ([HouseholdMessage.MAX_SKEW_MS]), its announcement at start too, so it announces itself once more then.
 */
internal object ClockJumpAnnounce {
  @Volatile private var jump: ClockJump? = null

  /** Before the first announcement: the clock it is made with is the one to compare with. */
  fun start() { jump = ClockJump { System.currentTimeMillis() - SystemClock.elapsedRealtime() } }

  /** A process that this event starts has no [jump] yet; it announces itself with the right clock anyway. */
  fun onClockChanged(context: Context, action: String?) {
    if (action != Intent.ACTION_TIME_CHANGED || jump?.jumped() != true) return
    Log.i("ImmortalHouseholdBus", "the clock jumped; announcing this Portal again")
    val app = context.applicationContext
    // Off the main thread: it reads saved files and signs.
    Thread({ SharedTimers.onClockSet(app); HouseholdListFeature.announce(app) }, "household-announce").apply { isDaemon = true; start() }
  }
}

/** Whether the wall clock moved against the time since the start ([offset]) by more than messages may be off. */
internal class ClockJump(private val offset: () -> Long) {
  private var known = offset()

  /** True once per jump. Small corrections add up until they matter. */
  @Synchronized fun jumped(): Boolean {
    val now = offset()
    if (abs(now - known) <= HouseholdMessage.MAX_SKEW_MS) return false
    known = now
    return true
  }
}
