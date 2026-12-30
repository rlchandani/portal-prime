/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.photosync

import com.immortal.launcher.SavedRows
import kotlin.math.abs

/**
 * What the clock said at a scan, beside the steady one that nobody can set ([steadyMs], since the Portal was switched
 * on). [bootMs] is when that was by the clock. [watchedMs] counts only time that really passed with the Portal on.
 */
internal data class PhotoSyncClock(val bootMs: Long, val steadyMs: Long, val watchedMs: Long) {
  /** The look after this one. Switched off and on in between, only the time since then counts. */
  fun next(nowMs: Long, steadyMs: Long): PhotoSyncClock {
    val passedMs = if (steadyMs >= this.steadyMs) steadyMs - this.steadyMs else steadyMs
    return PhotoSyncClock(nowMs - steadyMs, steadyMs, watchedMs + passedMs)
  }

  /**
   * The clock was set between this look and [next]: times from here on may have been taken from the wrong one. Null when
   * it wasn't, or when the Portal was off in between and nobody can tell.
   */
  fun wrongSince(next: PhotoSyncClock): Long? =
      bootMs.takeIf { next.steadyMs >= steadyMs && abs(next.bootMs - bootMs) > JUMP_MS }

  companion object {
    /** A smaller correction is the usual one. Portals further apart don't talk to each other anyway. */
    const val JUMP_MS = 2 * 60_000L

    fun first(nowMs: Long, steadyMs: Long) = PhotoSyncClock(nowMs - steadyMs, steadyMs, 0L)

    /** Whether photos may get times from the clock; [waiting] as [com.immortal.launcher.ClockTrust.waiting]. */
    fun sure(nowMs: Long, waiting: Boolean): Boolean = !waiting && nowMs >= SavedRows.CLOCK_SET_MS
  }
}
