/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/**
 * Whether a person at this Portal left the page that was listening. Whoever taps knows it; everything else that takes the
 * page (a call, an alarm, the sunrise light, a routine, a frame, the screen going dark) leaves a parent waiting for a
 * sound that won't come. So only a touch, a key or Home a moment before counts as a person, and nothing that came by
 * itself may hide behind it. Android's own onUserInteraction won't do: it also comes when a call opens over Home.
 */
internal object PersonHere {
  /** Long enough for a tap to open its page on a slow Portal. */
  const val JUST_NOW_MS = 3_000L
  @Volatile private var lastMs: Long? = null

  fun touched(nowMs: Long = MonotonicMs.now()) { lastMs = nowMs }

  fun left(nowMs: Long = MonotonicMs.now()): Boolean = !taken() && lastMs?.let { nowMs - it in 0..JUST_NOW_MS } == true

  private fun taken(): Boolean =
      ScreenOwner.interrupting() != null || RoutineScreenState.ownsScreen() || ScreenOwner.takesScreen(CallNow.call)

  internal fun resetForTest() { lastMs = null }
}

/**
 * The two pings that say that nobody is listening any more. Never over an alarm or a critical alert: then they come when it
 * is over. A call that rings aloud is heard first, for [RING_FIRST_MS]. Main thread.
 */
internal class IntercomEndSound(private val later: (Long, () -> Unit) -> Unit, private val sound: (Context) -> Unit) {
  private var wanted = 0

  fun ring(app: Context) {
    val which = ++wanted
    val call = CallNow.call
    val aloud = call != null && call.direction == CallDirection.INCOMING && call.phase.beforeAnswer && !call.silent
    if (aloud && !alarm()) later(RING_FIRST_MS) { whenQuiet(app, which) } else whenQuiet(app, which)
  }

  /** Listening again: what was to be said is no longer true. */
  fun cancel() { wanted++ }

  private fun whenQuiet(app: Context, which: Int) {
    if (which != wanted) return
    if (alarm()) later(LOOK_MS) { whenQuiet(app, which) } else sound(app)
  }

  private fun alarm(): Boolean = AlarmRinging.current() != null || CriticalTakeover.up

  companion object {
    const val RING_FIRST_MS = 2_500L
    const val LOOK_MS = 1_000L
  }
}
