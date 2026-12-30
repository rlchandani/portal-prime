/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Timer starts by hand from one surface. A second tap on the same timer does nothing while the first is still
 * starting and for [HOLD_MS] after the tap; another name or length starts at once. Main thread; times are uptime.
 */
internal class TimerStarts(
    private val scope: CoroutineScope,
    /** Starts it; false when it was refused. */
    private val start: suspend (name: String, durationMs: Long) -> Boolean,
    /** Counts a start that worked, for the timers used often. */
    private val count: suspend (name: String, durationMs: Long) -> Unit,
) {
  private val starting = mutableSetOf<Pair<String, Long>>()
  private val tappedAt = mutableMapOf<Pair<String, Long>, Long>()

  fun preset(minutes: Int) = begin("$minutes min", minutes * 60_000L, counted = false)

  /** A timer with a name: from the custom dialog or its own button. */
  fun named(name: String, durationMs: Long) {
    if (durationMs > 0L) begin(name, durationMs, counted = true)
  }

  /** Runs [action] unless a start was just tapped: that card has turned into Pause and +1 min under the finger. */
  fun act(action: () -> Unit) {
    if (starting.isEmpty() && !justTapped()) action()
  }

  private fun begin(name: String, durationMs: Long, counted: Boolean) {
    val key = TimerFavourites.spelling(name) to durationMs
    justTapped() // forgets the old taps
    if (key in starting || key in tappedAt) return
    starting += key
    tappedAt[key] = SystemClock.elapsedRealtime()
    scope.launch {
      val started = try { start(name, durationMs) } finally { starting -= key }
      if (started && counted) count(name, durationMs)
    }
  }

  private fun justTapped(): Boolean {
    val now = SystemClock.elapsedRealtime()
    tappedAt.values.removeAll { now - it >= HOLD_MS }
    return tappedAt.isNotEmpty()
  }

  companion object { const val HOLD_MS = 1_000L }
}

@Composable
internal fun rememberTimerStarts(
    start: suspend (String, Long) -> Boolean, count: suspend (String, Long) -> Unit,
): TimerStarts {
  val scope = rememberCoroutineScope()
  return remember(scope) { TimerStarts(scope, start, count) }
}

/** Holding a button only asks ([ask]); [remove] follows on yes. The question goes for good with its button or the page. */
@Composable
internal fun OftenTimersPlace(
    often: List<TimerFavourite>, remove: (TimerFavourite) -> Unit,
    ask: @Composable (TimerFavourite, onRemove: () -> Unit, onCancel: () -> Unit) -> Unit,
    content: @Composable (hold: (TimerFavourite) -> Unit) -> Unit,
) {
  var held by remember { mutableStateOf<TimerFavourite?>(null) }
  val inFront = LocalApprovedLauncherPageActive.current && LocalApprovedWidgetPageInput.current
  val asked = held?.takeIf { favourite -> inFront && often.any { it.key == favourite.key } }
  // Otherwise the question would be back with the page, or when the timer gets its button again.
  LaunchedEffect(asked, held) { if (asked == null) held = null }
  content { held = it }
  asked?.let { favourite -> ask(favourite, { held = null; remove(favourite) }, { held = null }) }
}

/** Which half of the Timers card shows, and what its taps may do. */
@Composable
internal fun TimerCardPlace(
    first: SharedTimer?, often: List<TimerFavourite>, starts: TimerStarts,
    onAct: (SharedTimerAction, id: String) -> Unit, remove: (TimerFavourite) -> Unit,
    ask: @Composable (TimerFavourite, onRemove: () -> Unit, onCancel: () -> Unit) -> Unit,
    ready: @Composable (hold: (TimerFavourite) -> Unit) -> Unit,
    running: @Composable (SharedTimer, onAct: (SharedTimerAction) -> Unit) -> Unit,
) {
  OftenTimersPlace(often, remove, ask) { hold ->
    if (first == null) ready(hold) else running(first) { action -> starts.act { onAct(action, first.id) } }
  }
}
