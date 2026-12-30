/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * How often a YouTube player whose render process died is built again by itself. Being ready doesn't clear the count: a
 * player that dies on its video is ready each time before it does. Nor does a person's tap, which gets one player and
 * no more. Main thread only; times are elapsedRealtime.
 */
internal class YouTubeRebuildLimit {
  private var rebuilds = 0
  private var readyAt: Long? = null

  fun ready(nowMs: Long) {
    if (readyAt == null) readyAt = nowMs
  }

  /** The player died. True: build another one. */
  fun mayRebuild(nowMs: Long): Boolean {
    if (readyAt?.let { nowMs - it >= LIVED_MS } == true) rebuilds = 0
    readyAt = null
    if (rebuilds >= MAX_REBUILDS) return false
    rebuilds++
    return true
  }

  companion object {
    const val MAX_REBUILDS = 2
    /** A player that was ready for this long worked: its end is a new fault, not the same one again. */
    const val LIVED_MS = 60_000L
  }
}
