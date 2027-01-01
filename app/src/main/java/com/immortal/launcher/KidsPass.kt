/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.SystemClock

/**
 * One try of the kids PIN, from any screen of this Portal, and the only place that counts tries. A screen shows [Answer.entry]
 * and never writes its own copy back: with two open, one could wipe out what the other had counted.
 */
internal object KidsPins {
  enum class Result { RIGHT, WRONG, RESTING }

  data class Answer(val result: Result, val entry: CcPinEntry)

  fun ask(context: Context, pin: String, clock: CcPinClock = CcPinClock.now(context),
          store: CcPinTriesStore? = CcPinTriesPrefs(context)): Answer = synchronized(CcKidsPinAttempts) {
    val entry = CcKidsPinAttempts.open(clock, store)
    when {
      entry.locked(clock.elapsed) -> Answer(Result.RESTING, entry.copy(error = CcPinEntry.LOCKED))
      ControlCenterConfig.checkKidsPin(context, pin) -> {
        CcKidsPinAttempts.reset(store)
        Answer(Result.RIGHT, entry)
      }
      else -> {
        val failed = entry.failed(clock.elapsed)
        CcKidsPinAttempts.keep(failed, clock, store)
        Answer(if (failed.locked(clock.elapsed)) Result.RESTING else Result.WRONG, failed)
      }
    }
  }
}

/**
 * Lets a screen show a phone's pairing code. A paired phone can turn kids mode off, so in kids mode the code needs the kids
 * PIN; without a PIN it stays open, as a phone is the grown-ups' only way back then. Only [free] and [with] make one.
 */
internal class KidsPass private constructor(private val until: Long?) {
  /** Given for the PIN: ends by itself, and when its page is left. */
  val asked: Boolean get() = until != null

  /** Asked again for every code: kids mode may have been turned on since, or the PIN entered too long ago. */
  fun holds(context: Context, now: Long = SystemClock.elapsedRealtime()): Boolean =
      until == null && !KidsLock.asksPin(context) || until != null && now < until

  companion object {
    /** Null where the PIN is needed. */
    fun free(context: Context): KidsPass? = if (KidsLock.asksPin(context)) null else KidsPass(until = null)

    /** A code lasts as long as well. */
    const val LASTS_MS = 5 * 60_000L

    fun with(context: Context, pin: String, clock: CcPinClock = CcPinClock.now(context),
             store: CcPinTriesStore? = CcPinTriesPrefs(context)): Pair<KidsPins.Answer, KidsPass?> {
      val answer = KidsPins.ask(context, pin, clock, store)
      return answer to if (answer.result == KidsPins.Result.RIGHT) KidsPass(until = clock.elapsed + LASTS_MS) else null
    }
  }
}
