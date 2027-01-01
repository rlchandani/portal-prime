/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/**
 * Lets a screen show a phone's pairing code. A paired phone can turn kids mode off, so in kids mode the code needs the kids
 * PIN; without a PIN it stays open, as a phone is the grown-ups' only way back then. Only [free] and [with] make one.
 */
internal class KidsPass private constructor(private val withPin: Boolean) {
  /** Asked again for every code: kids mode may have been turned on since. */
  fun holds(context: Context): Boolean = withPin || !KidsLock.asksPin(context)

  enum class Try { RIGHT, WRONG, RESTING }

  companion object {
    /** Null where the PIN is needed. */
    fun free(context: Context): KidsPass? = KidsPass(withPin = false).takeIf { it.holds(context) }

    /** One try. The tries and the rest after too many are the same as on Home Control's pad ([CcKidsPinAttempts]). */
    fun with(context: Context, pin: String, clock: CcPinClock = CcPinClock.now(context),
             store: CcPinTriesStore? = CcPinTriesPrefs(context)): Pair<Try, KidsPass?> = synchronized(CcKidsPinAttempts) {
      val entry = CcKidsPinAttempts.open(clock, store)
      if (entry.locked(clock.elapsed)) return@synchronized Try.RESTING to null
      if (ControlCenterConfig.checkKidsPin(context, pin)) {
        CcKidsPinAttempts.reset(store)
        return@synchronized Try.RIGHT to KidsPass(withPin = true)
      }
      val failed = entry.failed(clock.elapsed)
      CcKidsPinAttempts.keep(failed, clock, store)
      (if (failed.locked(clock.elapsed)) Try.RESTING else Try.WRONG) to null
    }
  }
}
