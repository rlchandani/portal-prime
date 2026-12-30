/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import java.util.Date
import java.util.TimeZone

/**
 * A minute-resolution wall clock backed by the system's [Intent.ACTION_TIME_TICK] (plus explicit time/zone changes),
 * NOT a Compose `delay` loop.
 *
 * Why this exists: Home's greeting and briefing used raw `produceState { delay(...); value = Date() }` timers, which
 * are continuations parked on the Compose frame clock. When the screensaver (a DreamService) draws over a
 * still-RESUMED HomeActivity, the window stops producing frames and those timers quiesce — and the only things that
 * would restart them (an `active`-key flip / `OnResume`) need a Stop→Resume cycle that never happens behind the Dream.
 * Result: Home froze on its morning render for hours. `ACTION_TIME_TICK` is a system broadcast that fires once a
 * minute whenever the screen is on, independent of the activity's frame clock (the same family the Dream clock
 * trusts), so a clock driven by it keeps advancing even while the window is occluded.
 *
 * The receiver is scoped to the composition via [DisposableEffect] and unregistered when it leaves. It is registered
 * [ContextCompat.RECEIVER_NOT_EXPORTED] — all three actions are protected system broadcasts, so only the OS delivers them.
 * With [running] false (a hidden page) nothing is registered and the last time is kept.
 */
@Composable
internal fun rememberWallClockMinute(running: Boolean = true): State<Date> {
  val context = LocalContext.current
  val now = remember { mutableStateOf(Date()) }
  DisposableEffect(context, running) {
    if (!running) return@DisposableEffect onDispose {}
    now.value = Date() // re-read immediately on (re)entry, so a reveal doesn't wait up to a minute for the first tick.
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(c: Context, intent: Intent) { now.value = Date() }
    }
    ContextCompat.registerReceiver(
        context, receiver,
        IntentFilter().apply {
          addAction(Intent.ACTION_TIME_TICK)
          addAction(Intent.ACTION_TIME_CHANGED)
          addAction(Intent.ACTION_TIMEZONE_CHANGED)
        },
        ContextCompat.RECEIVER_NOT_EXPORTED)
    onDispose { runCatching { context.unregisterReceiver(receiver) } }
  }
  return now
}

/**
 * [words] of the wall clock and [keys] (everything else it uses): worked out again on every tick of [clock], while a
 * reader recomposes only when the outcome differs.
 */
@Composable
internal fun <T> rememberByMinute(clock: State<Date>, vararg keys: Any?, words: (nowMillis: Long) -> T): State<T> =
    remember(clock, *keys) { derivedStateOf { words(clock.value.time) } }

/** A local calendar day: days since the epoch in [zoneId]. */
internal data class WallClockDay(val index: Long, val zoneId: String) {
  companion object {
    private const val DAY_MS = 86_400_000L

    fun of(ms: Long, zone: TimeZone = TimeZone.getDefault()) = WallClockDay(index(ms, zone), zone.id)

    fun index(ms: Long, zone: TimeZone): Long = Math.floorDiv(ms + zone.getOffset(ms), DAY_MS)
  }
}

/** [rememberWallClockMinute] for words that change only with the day or zone: a reader recomposes only then. */
@Composable
internal fun rememberWallClockDay(running: Boolean = true): State<WallClockDay> {
  val minute = rememberWallClockMinute(running)
  return remember(minute) { derivedStateOf { WallClockDay.of(minute.value.time) } }
}
