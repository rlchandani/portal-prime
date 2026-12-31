/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput

/** What a held + or − does to a timer's length. `done` counts the steps of this hold so far; null: nothing more to do. Pure. */
internal object HoldSteps {
  const val MAX_MINUTES = 180
  const val SECOND_STEP = 5
  private const val MINUTE_LANDING = 5
  private const val SINGLE_STEPS = 10
  private const val FIRST_MS = 500L
  /** Longer than the later ones: a slow press, up to 850 ms, is still one step. */
  private const val SECOND_MS = 350L
  private const val SINGLE_MS = 120L
  private const val LANDING_MS = 200L

  /** One minute at a time, then from one multiple of five to the next. */
  fun minutes(value: Int, up: Boolean, done: Int): Int? {
    val next = when {
      done < SINGLE_STEPS -> if (up) value + 1 else value - 1
      up -> (value / MINUTE_LANDING + 1) * MINUTE_LANDING
      else -> (value - 1).floorDiv(MINUTE_LANDING) * MINUTE_LANDING
    }.coerceIn(0, MAX_MINUTES)
    return next.takeIf { it != value }
  }

  /** Round the minute, but not past 0. */
  fun seconds(value: Int, up: Boolean, done: Int): Int? =
      if (done > 0 && value == 0) null else (value + (if (up) SECOND_STEP else -SECOND_STEP)).mod(60)

  /** The wait before the next step. */
  fun waitMs(done: Int): Long = when {
    done == 0 -> FIRST_MS
    done == 1 -> SECOND_MS
    done < SINGLE_STEPS -> SINGLE_MS
    else -> LANDING_MS
  }
}

/**
 * Calls [onStep] again and again while a finger stays on the element, until it returns false, the finger lifts or leaves,
 * or the element goes. Put it before the clickable: a hold that has stepped takes the finger's lift away from it, so a tap
 * and a hold never both count. A remote's key and a screen reader only reach the click.
 */
@Composable
internal fun Modifier.repeatWhileHeld(onStep: (done: Int) -> Boolean): Modifier {
  val step by rememberUpdatedState(onStep)
  return pointerInput(Unit) {
    awaitEachGesture {
      val finger = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).id
      var done = 0
      var more = true
      while (true) {
        val ended = if (more) withTimeoutOrNull(HoldSteps.waitMs(done)) { awaitLetGo(finger, held = done > 0) }
            else awaitLetGo(finger, held = true)
        if (ended != null) break
        more = step(done)
        done++
      }
    }
  }
}

/** Returns once [finger] lifted, left the element or was taken by a scroll. While [held], nothing else gets its moves. */
private suspend fun AwaitPointerEventScope.awaitLetGo(finger: PointerId, held: Boolean) {
  while (true) {
    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == finger } ?: return
    val letGo = !change.pressed || change.isOutOfBounds(size, extendedTouchPadding)
    if (held) change.consume()
    if (letGo) return
    if (!held && awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == finger && it.isConsumed }) return
  }
}
