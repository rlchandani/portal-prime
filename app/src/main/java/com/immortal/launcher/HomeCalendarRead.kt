/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.delay

private const val REFRESH_MS = 30L * 60 * 1000

/** The minute clock of a Home card. It rests while Home is hidden and is right again as soon as Home is back. */
@Composable
internal fun rememberHomeClock(): State<Date> = rememberWallClockMinute(running = LocalApprovedLauncherPageActive.current)

/** This Portal's time zone, noticed by [clock] when it changes. */
@Composable
internal fun rememberZoneId(clock: State<Date>): String = rememberByMinute(clock) { TimeZone.getDefault().id }.value

/**
 * A card's calendar read: every 30 minutes, and at once for another [url], [revision] or [zoneId]. The zone counts
 * because an all-day event, or one without a zone, gets its moments from it when the feed is read.
 *
 * [none] is the state without a calendar, [reading] the held state while a read is out. [read] is told whether it is the
 * first since one of the three changed.
 */
@Composable
internal fun <T> produceHomeCalendar(
    initial: T,
    url: String?,
    zoneId: String,
    revision: Int,
    none: (url: String?) -> T,
    reading: (held: T, url: String) -> T,
    read: suspend (url: String, first: Boolean) -> T,
): State<T> {
  val next = remember(url, zoneId, revision) { longArrayOf(0L) }
  return produceHomeState(initial, url, zoneId, revision) {
    if (url.isNullOrBlank()) {
      value = none(url)
      return@produceHomeState
    }
    while (true) {
      val remaining = next[0] - SystemClock.elapsedRealtime()
      if (remaining > 0) delay(remaining)
      value = reading(value, url)
      value = read(url, next[0] == 0L)
      next[0] = SystemClock.elapsedRealtime() + REFRESH_MS
    }
  }
}
