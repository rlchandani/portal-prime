/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * What the photo frame knows of the household calendar behind [url]. A read that failed leaves the events it has, for a
 * day like the reader's own; those that are over drop out when they are drawn. Pure; times are elapsed time.
 */
internal data class PhotoFrameAgenda(
    val url: String? = null,
    val events: List<CalendarFeed.Event> = emptyList(),
    /** The last read failed. */
    val unavailable: Boolean = false,
    /** Reads that failed in a row since the network last came back. */
    val failures: Int = 0,
    /** Something was answered, good or bad. Until then nothing is known, not even that there is nothing. */
    val answered: Boolean = false,
    /** When the last good read was answered. */
    val goodAtMs: Long? = null,
) {
  /** Another calendar starts empty. */
  fun of(url: String?): PhotoFrameAgenda = if (url == this.url) this else PhotoFrameAgenda(url)

  fun after(result: CalendarFeed.Result, nowMs: Long): PhotoFrameAgenda =
      if (!result.unavailable) copy(events = result.events, unavailable = false, failures = 0, answered = true, goodAtMs = nowMs)
      else {
        val fresh = goodAtMs != null && nowMs - goodAtMs < CalendarFeedReader.MAX_AGE_MILLIS
        copy(events = result.events.ifEmpty { if (fresh) events else emptyList() }, unavailable = true,
            failures = failures + 1, answered = true)
      }

  /** The network is back: the waits begin again. */
  fun networkReturned(): PhotoFrameAgenda = copy(failures = 0)

  /** Until the next read: [refreshMs] after a good one, after failures the steps of the weather on Home (1 to 15 minutes). */
  fun waitMs(refreshMs: Long): Long =
      if (!unavailable) refreshMs else minOf(refreshMs, HomeWeatherKeep.waitMs(null, null, 0L, failures))

  /** Instead of events, when there are none to show: null while nothing was answered yet. */
  fun emptyText(nowMs: Long): String? = when {
    !answered -> null
    unavailable && events.none { it.endMillis > nowMs } -> "Calendar unavailable"
    else -> "Nothing scheduled"
  }
}
