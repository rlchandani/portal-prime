/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * How long a touch outweighs the camera's "nobody": [HOLD_MS] after the last one, then [expired] runs once. Many touches
 * share one waiting check, so with the screen off (no touches) at most one is left. Main thread, except [cancel].
 */
internal class TouchHold(
    private val nowMs: () -> Long,
    private val post: (Runnable, delayMs: Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val expired: () -> Unit,
) {
  private var lastTouchMs = 0L
  private var waiting = false
  private val waitingCheck = Runnable { checkNow() }

  @Synchronized fun touched() {
    lastTouchMs = nowMs()
    if (!waiting) checkIn(HOLD_MS)
  }

  @Synchronized fun cancel() {
    if (!waiting) return
    waiting = false
    remove(waitingCheck)
  }

  private fun checkIn(delayMs: Long) {
    waiting = true
    post(waitingCheck, delayMs)
  }

  private fun checkNow() {
    val over = synchronized(this) {
      if (!waiting) return
      waiting = false
      val left = lastTouchMs + HOLD_MS - nowMs()
      if (left > 0) checkIn(left)
      left <= 0
    }
    if (over) expired()
  }

  companion object { const val HOLD_MS = 15 * 60_000L }
}
