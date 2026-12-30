/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.photosync

/**
 * How often to exchange lists with a peer. Some Portals never agree (more photos than a list holds, an older version,
 * deletions that aren't shared): each exchange that left all as it was doubles the wait, up to [MAX_GAP_MS]. So does
 * one that failed, from [FAILED_GAP_MS] to [MAX_FAILED_GAP_MS]: a photo may never fit. Times are of the steady clock. Used by the one worker only.
 */
internal class PhotoSyncPace {
  private data class Last(val state: String, val atMs: Long, val gapMs: Long)

  private val last = HashMap<String, Last>()

  /** [state]: all that decides what an exchange with [peer] would do, on both sides. */
  fun due(peer: String, state: String, nowMs: Long): Boolean {
    val before = last[peer] ?: return true
    return nowMs - before.atMs >= if (before.state == state) before.gapMs else MIN_GAP_MS
  }

  /** An exchange with [peer] began at [nowMs]; [completed] false: it failed, or not every wanted photo came. */
  fun tried(peer: String, state: String, nowMs: Long, completed: Boolean) {
    val before = last[peer]?.takeIf { it.state == state }
    val gapMs = when {
      !completed -> ((before?.gapMs ?: 0L) * 2).coerceIn(FAILED_GAP_MS, MAX_FAILED_GAP_MS)
      before == null -> MIN_GAP_MS
      else -> (before.gapMs * 2).coerceAtMost(MAX_GAP_MS)
    }
    last[peer] = Last(state, nowMs, gapMs)
  }

  companion object {
    const val MIN_GAP_MS = 15_000L
    const val MAX_GAP_MS = 60 * 60_000L
    const val FAILED_GAP_MS = 60_000L
    const val MAX_FAILED_GAP_MS = 10 * 60_000L
  }
}
