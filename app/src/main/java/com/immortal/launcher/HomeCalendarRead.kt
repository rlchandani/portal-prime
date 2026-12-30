/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private const val REFRESH_MS = 30L * 60 * 1000

/** The minute clock of a Home card. It rests while Home is hidden and is right again as soon as Home is back. */
@Composable
internal fun rememberHomeClock(): State<Date> = rememberWallClockMinute(running = LocalApprovedLauncherPageActive.current)

/** This Portal's time zone, noticed by [clock] when it changes. */
@Composable
internal fun rememberZoneId(clock: State<Date>): String = rememberByMinute(clock) { TimeZone.getDefault().id }.value

/** When a card's calendar is due again. It outlives a visit to Home, and starts over with another calendar, zone or request. */
internal class HomeCalendarPace {
  /** Elapsed time (since boot), as all times here; 0 before the first answer. */
  var dueAtMs = 0L
  var answeredAtMs = 0L
  /** Whether the last answer was a failure, and how many there were in a row since the network last came back. */
  var failing = false
  var failures = 0
  /** [NetworkReturns] before the last request. */
  var returns = 0
}

/**
 * Keeps this state up to date with [read] until cancelled: [refreshMs] after a good answer. After one that [failed] it is
 * tried again in 1, 2, 4, 8 and then 15 minutes, never later than [refreshMs], but at once when [networkReturns] counts
 * on, and a new visit waits a minute at most. [reading] marks the held state while a request is out; tries after a
 * failure are silent, so the card doesn't blink. [read] is told whether it is the first of this [pace].
 */
internal suspend fun <T> MutableState<T>.keepHomeCalendar(
    pace: HomeCalendarPace,
    nowMs: () -> Long,
    failed: (T) -> Boolean,
    reading: (held: T) -> T,
    wait: suspend (Long) -> Unit = { delay(it) },
    networkReturns: StateFlow<Int> = NetworkReturns.count,
    refreshMs: Long = REFRESH_MS,
    read: suspend (first: Boolean) -> T,
) {
  if (pace.failing) pace.dueAtMs = minOf(pace.dueAtMs, pace.answeredAtMs + HomeWeatherKeep.RETRY_MS)
  while (true) {
    val remaining = pace.dueAtMs - nowMs()
    if (remaining > 0) {
      if (!pace.failing) wait(remaining)
      else if (untilNetworkReturns(networkReturns, pace.returns) { wait(remaining) }) pace.failures = 0
    }
    if (!pace.failing) value = reading(value)
    val returns = networkReturns.value
    val answer = read(pace.dueAtMs == 0L)
    value = answer
    // Only after the answer: a request that is cut off by leaving Home stays due.
    pace.returns = returns
    pace.failing = failed(answer)
    pace.failures = if (pace.failing) pace.failures + 1 else 0
    pace.answeredAtMs = nowMs()
    pace.dueAtMs = pace.answeredAtMs +
        if (pace.failing) minOf(refreshMs, HomeWeatherKeep.waitMs(null, null, pace.answeredAtMs, pace.failures)) else refreshMs
  }
}

/**
 * A card's calendar read: at the pace of [keepHomeCalendar], and at once for another [url], [revision] or [zoneId]. The
 * zone counts because an all-day event, or one without a zone, gets its moments from it when the feed is read.
 *
 * [none] is the state without a calendar, [reading] the held state while a read is out, [failed] whether a read's answer
 * was no good. [read] is told whether it is the first since one of the three changed.
 */
@Composable
internal fun <T> produceHomeCalendar(
    initial: T,
    url: String?,
    zoneId: String,
    revision: Int,
    none: (url: String?) -> T,
    reading: (held: T, url: String) -> T,
    failed: (T) -> Boolean,
    read: suspend (url: String, first: Boolean) -> T,
): State<T> {
  val pace = remember(url, zoneId, revision) { HomeCalendarPace() }
  return produceHomeState(initial, url, zoneId, revision) {
    if (url.isNullOrBlank()) value = none(url)
    else keepHomeCalendar(pace, nowMs = { SystemClock.elapsedRealtime() }, failed = failed,
        reading = { reading(it, url) }) { first -> read(url, first) }
  }
}
