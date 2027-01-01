/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * One announcement's voice. A call that begins meanwhile, ours or another app's, ends it at once, also before its first
 * word; the card stays. Looked at [CHECK_MS] apart, because another app's call tells nobody. Main thread.
 */
internal class AnnouncementHush(
    private val later: (Long, () -> Unit) -> Unit,
    private val inCall: () -> Boolean,
    /** Give back the volume and the audio focus now, and not when the announcement would have ended. */
    private val giveBack: () -> Unit,
) {
  private var over = false
  private var stop: (() -> Unit)? = null

  /** [speak] begins after [speakAfterMs] and returns how to silence it; null for a chime alone. */
  fun begin(speakAfterMs: Long, watchMs: Long, speak: (() -> () -> Unit)?) {
    if (speak != null) later(speakAfterMs) { if (!look()) stop = speak() }
    watch(watchMs)
  }

  private fun watch(leftMs: Long) {
    if (leftMs <= 0) return
    later(CHECK_MS) { if (!look()) watch(leftMs - CHECK_MS) }
  }

  /** True once a call has silenced it. */
  private fun look(): Boolean {
    if (over || !inCall()) return over
    over = true
    stop?.invoke()
    giveBack()
    return true
  }

  companion object {
    const val CHECK_MS = 250L
  }
}
