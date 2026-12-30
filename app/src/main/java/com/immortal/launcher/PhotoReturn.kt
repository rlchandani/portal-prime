/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * When to ask for the household's own photos again while the built-in ones stand in for them: after 1, 2 and 5 minutes,
 * then every 15, and once an hour after a day (the album may be gone for good). A network that comes back starts this
 * over. Pure; times are uptime.
 */
internal class PhotoReturn {
  private var sinceMs = 0L
  private var standInMs = 0L
  private var backMs: Long? = null
  private var asked = 0
  private var crashed = false

  /**
   * The built-in photos take over. Right after the own ones were back, those can't be shown after all: no new start.
   * With [crashed] they broke the slideshow's web page, which they may do again hours later: then only a day counts.
   */
  fun standsIn(nowMs: Long, crashed: Boolean = false) {
    standInMs = nowMs
    this.crashed = crashed
    val back = backMs
    if (back != null && nowMs - back < (if (crashed) DAY_MS else HELD_MS)) return
    sinceMs = nowMs
    asked = 0
  }

  /** How long to wait before asking again. Each call is one step. */
  fun nextWaitMs(nowMs: Long): Long {
    if (nowMs - sinceMs >= DAY_MS) return HOUR_MS
    val step = STEPS_MIN[minOf(asked, STEPS_MIN.lastIndex)]
    asked++
    return step * MINUTE_MS
  }

  /** Whether that is a reason to ask now. After a crash it isn't: the network was not what was missing. */
  fun networkReturned(nowMs: Long): Boolean {
    if (crashed) return false
    sinceMs = nowMs
    asked = 0
    return true
  }

  /** The own photos are back; answers how long the built-in ones stood in. */
  fun tookOver(nowMs: Long): Long {
    backMs = nowMs
    return nowMs - standInMs
  }

  companion object {
    const val MINUTE_MS = 60_000L
    /** A start that a good answer began gets this long before the next question, which would end it. */
    const val START_MS = 5 * MINUTE_MS
    private const val HOUR_MS = 60 * MINUTE_MS
    private const val DAY_MS = 24 * HOUR_MS
    /** Own photos that were up this long did work. */
    private const val HELD_MS = 15 * MINUTE_MS
    private val STEPS_MIN = longArrayOf(1, 2, 5, 15)

    /** The built-in photos only stand in for a source of photos; they can also be what was chosen. */
    fun isFor(source: PhotoFrameSource): Boolean = when (source) {
      PhotoFrameSource.DefaultFeed, is PhotoFrameSource.WebPage -> false
      is PhotoFrameSource.Folder, is PhotoFrameSource.SharedAlbum, is PhotoFrameSource.Immich,
      is PhotoFrameSource.WebDav, is PhotoFrameSource.Smb -> true
    }
  }
}
