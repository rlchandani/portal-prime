/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.MutableState
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The last good weather [reading], when it was read and when it stops passing as current. Times are elapsed time (since
 * boot), so a clock that is set or jumps changes nothing. In memory only.
 */
internal data class HomeWeatherKeep<out T : Any>(
    val reading: T,
    val readAtMs: Long,
    val expiresAtMs: Long = readAtMs + KEEP_MS,
) {
  /** The reading while it may still pass as current, else null. */
  fun shown(nowMs: Long): T? = reading.takeIf { nowMs < expiresAtMs }

  companion object {
    const val KEEP_MS = 3L * 60 * 60 * 1000
    const val REFRESH_MS = 30L * 60 * 1000
    const val RETRY_MS = 60_000L
    const val RETRY_MAX_MS = 15L * 60 * 1000
    const val DAY_CHECK_MS = 60_000L

    /**
     * What to keep once a request answered [result]: null is a failure, which leaves [previous] and its age alone.
     * [leftMs] is how long the result itself stays true (a forecast's day ends at midnight), null when it has no end.
     */
    fun <T : Any> after(
        previous: HomeWeatherKeep<T>?, result: T?, nowMs: Long, leftMs: Long? = null,
    ): HomeWeatherKeep<T>? =
        if (result != null) HomeWeatherKeep(result, nowMs, nowMs + minOf(KEEP_MS, leftMs ?: KEEP_MS))
        else previous?.takeIf { it.shown(nowMs) != null }

    /**
     * Time to the next request. It follows the request's [result], not what is shown, and ends when [kept] runs out.
     * [failures] in a row, this one included, make it 1, 2, 4, 8 and then 15 minutes.
     */
    fun waitMs(result: Any?, kept: HomeWeatherKeep<*>?, nowMs: Long, failures: Int = 1): Long {
      val pace = if (result != null) REFRESH_MS else minOf(RETRY_MAX_MS, RETRY_MS shl (failures - 1).coerceIn(0, 4))
      return if (kept == null) pace else minOf(pace, kept.expiresAtMs - nowMs)
    }
  }
}

/**
 * Keeps this state up to date with [load] (null = failed) until cancelled. With [once], the first success is the last
 * request of this visit until that answer is over, e.g. at midnight with Home left open; its [wait] still tells the next
 * visit when a new one is due, [pause] does not. [leftMs] as in [HomeWeatherKeep.after]; an answer that is already over
 * counts as failed. Failures are tried again ever later, but at once when [networkReturns] counts on, and a new visit
 * waits a minute at most. With [outlasts] a reading, even one that is over, stays up until the next answer: for what
 * hardly differs from one day to the next.
 */
internal suspend fun <T : Any> MutableState<HomeWeatherKeep<T>?>.keepHomeWeather(
    once: Boolean,
    nowMs: () -> Long,
    wait: suspend (Long) -> Unit,
    leftMs: (T) -> Long? = { null },
    pause: suspend (Long) -> Unit = { delay(it) },
    networkReturns: StateFlow<Int> = NetworkReturns.count,
    outlasts: Boolean = false,
    load: suspend () -> T?,
) {
  var failures = 0
  while (true) {
    // Before the request, which can take a while: an outdated reading must not stay up during it.
    value = value?.takeIf { it.shown(nowMs()) != null }
    val returns = networkReturns.value
    val answer = load()
    val now = nowMs()
    val left = answer?.let(leftMs)
    val result = answer?.takeIf { left == null || left > 0 }
    val kept = if (outlasts) answer?.let { HomeWeatherKeep(it, now, Long.MAX_VALUE) } ?: value
        else HomeWeatherKeep.after(value, result, now, left)
    value = kept
    if (result == null) {
      val due = HomeWeatherKeep.waitMs(null, kept, now, ++failures)
      val back = untilNetworkReturns(networkReturns, returns) {
        val first = minOf(due, HomeWeatherKeep.RETRY_MS)
        wait(first)
        if (due > first) pause(due - first)
      }
      if (back) failures = 0
      continue
    }
    failures = 0
    wait(minOf(HomeWeatherKeep.waitMs(result, kept, now), left ?: Long.MAX_VALUE))
    if (once) {
      awaitEnd(pause) { leftMs(result) }
      if (!outlasts) value = null
    }
  }
}

/** [wait], cut short when [returns] is no longer [seen]; true when it was. */
internal suspend fun untilNetworkReturns(returns: StateFlow<Int>, seen: Int, wait: suspend () -> Unit): Boolean = coroutineScope {
  if (returns.value != seen) return@coroutineScope true
  val waiting = launch(start = CoroutineStart.UNDISPATCHED) { wait() }
  if (!waiting.isActive) return@coroutineScope false
  val signal = launch(start = CoroutineStart.UNDISPATCHED) {
    returns.first { it != seen }
    waiting.cancel()
  }
  waiting.join()
  signal.cancel()
  waiting.isCancelled
}

/** Until [leftMs] runs out; never when it is null. Looks every minute, so a clock that was set is noticed. */
private suspend fun awaitEnd(pause: suspend (Long) -> Unit, leftMs: () -> Long?) {
  while (true) {
    val left = leftMs() ?: awaitCancellation()
    if (left <= 0) return
    pause(minOf(left, HomeWeatherKeep.DAY_CHECK_MS))
  }
}

/**
 * What [read] answers on [io], or null when the saved unit ([unitNow]) is no longer [unit]. Another Portal can change it
 * while Home is open: [changed] then moves the whole card to the new unit, and the answer of either unit is dropped.
 */
internal suspend fun <T : Any> readInUnit(
    unit: Boolean,
    unitNow: () -> Boolean,
    changed: (Boolean) -> Unit,
    io: CoroutineContext = Dispatchers.IO,
    read: () -> T?,
): T? {
  // The unit is read after the answer, so a change during the request is seen too.
  val (answer, saved) = withContext(io) { read() to unitNow() }
  if (saved == unit) return answer
  changed(saved)
  return null
}

/** When the hourly strip looks at the clock: hours start on a quarter of UTC in every time zone. */
internal object HomeWeatherHour {
  private const val QUARTER_MS = 15L * 60 * 1000
  private const val CHECK_MS = 60_000L

  fun quarter(nowMs: Long): Long = nowMs - Math.floorMod(nowMs, QUARTER_MS)

  /** At the next quarter, but within a minute, so a clock that was set or slept is noticed. */
  fun nextCheckMs(nowMs: Long): Long = minOf(CHECK_MS, quarter(nowMs) + QUARTER_MS - nowMs)
}
