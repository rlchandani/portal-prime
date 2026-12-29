/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.MutableState
import kotlinx.coroutines.awaitCancellation

/**
 * The last good weather [reading] and when it was read. Times are elapsed time (since boot), so a clock that is set or
 * jumps changes nothing. In memory only.
 */
internal data class HomeWeatherKeep<out T : Any>(val reading: T, val readAtMs: Long) {
  /** The reading while it may still pass as current, else null. */
  fun shown(nowMs: Long): T? = reading.takeIf { nowMs - readAtMs < KEEP_MS }

  companion object {
    const val KEEP_MS = 3L * 60 * 60 * 1000
    const val REFRESH_MS = 30L * 60 * 1000
    const val RETRY_MS = 60_000L

    /** What to keep once a request answered [result]: null is a failure, which leaves [previous] and its age alone. */
    fun <T : Any> after(previous: HomeWeatherKeep<T>?, result: T?, nowMs: Long): HomeWeatherKeep<T>? =
        if (result != null) HomeWeatherKeep(result, nowMs) else previous?.takeIf { it.shown(nowMs) != null }

    /** Time to the next request. It follows the request's [result], not what is shown, and ends early when [kept] runs out. */
    fun waitMs(result: Any?, kept: HomeWeatherKeep<*>?, nowMs: Long): Long = when {
      result != null -> REFRESH_MS
      kept == null -> RETRY_MS
      else -> minOf(RETRY_MS, kept.readAtMs + KEEP_MS - nowMs)
    }
  }
}

/**
 * Keeps this state up to date with [load] (null = failed) until cancelled. With [once], the first success is the last
 * request of this visit; its [wait] still tells the next visit when a new one is due.
 */
internal suspend fun <T : Any> MutableState<HomeWeatherKeep<T>?>.keepHomeWeather(
    once: Boolean,
    nowMs: () -> Long,
    wait: suspend (Long) -> Unit,
    load: suspend () -> T?,
) {
  while (true) {
    // Before the request, which can take a while: an outdated reading must not stay up during it.
    value = value?.takeIf { it.shown(nowMs()) != null }
    val result = load()
    val now = nowMs()
    val kept = HomeWeatherKeep.after(value, result, now)
    value = kept
    wait(HomeWeatherKeep.waitMs(result, kept, now))
    if (once && result != null) awaitCancellation()
  }
}
