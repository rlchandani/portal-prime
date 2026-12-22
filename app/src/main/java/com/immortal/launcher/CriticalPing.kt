/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * While the ping of a critical alert sounds, a Home Assistant message's sound or speech would mask it, so those start
 * just after it, and one already playing is stopped ([silence]). Only the ping: during the rest of the alert they are
 * heard as usual. Any thread.
 */
internal class CriticalPing(private val silence: () -> Unit = {}, private val now: () -> Long) {
  @Volatile private var untilMs: Long? = null

  fun sounding(forMs: Long) {
    untilMs = now() + forMs
    silence()
  }

  fun leftMs(): Long = untilMs?.let { (it - now()).coerceAtLeast(0L) } ?: 0L

  /** Runs [block] now, or through [later] once no ping sounds any more (a second alert may have begun). */
  fun after(later: (delayMs: Long, block: () -> Unit) -> Unit, block: () -> Unit) {
    val left = leftMs()
    if (left == 0L) block() else later(left) { after(later, block) }
  }

  companion object { val household = CriticalPing({ CriticalAnswers.silenceMessages() }, MonotonicMs::now) }
}
