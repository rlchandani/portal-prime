/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/** What "Delete" on one video message, or "Delete all", is doing. Kept by the screen, so turning the Portal doesn't forget it. */
@Stable
internal class DeleteAsk(private val question: MutableState<Boolean>, private val tapped: MutableState<Boolean>) {
  val asks: Boolean get() = question.value

  /**
   * The words the button keeps room for. Once it has asked, that is the question for as long as the screen is open: shrinking
   * when the time is over, or when the next message takes its place, would slide the button beside it under the finger.
   * Upright there is no room to grow into, so always.
   */
  fun roomFor(layout: LayoutClass): String? = if (tapped.value || layout.compactPortrait) TAP_TO_DELETE else null

  /** The first tap asks, the second does it. */
  fun tap(delete: () -> Unit) {
    if (asks) { question.value = false; delete() } else { question.value = true; tapped.value = true }
  }

  /** The page was left: the next tap asks again. */
  fun forget() { question.value = false }
}

/** The question goes away by itself, or with another message ([about]); see [rememberTapAgain]. [wait] is for tests. */
@Composable
internal fun rememberDeleteAsk(about: Any?, wait: suspend () -> Unit = { waitTapAgain() }): DeleteAsk {
  val question = rememberTapAgain(about, wait)
  val tapped = remember { mutableStateOf(false) }
  return remember(question) { DeleteAsk(question, tapped) }
}

/** "Delete", and for a few seconds after a tap "Tap to delete". [calm] is its look while it doesn't ask. */
@Composable
internal fun CallDeletePill(ask: DeleteAsk, calm: CallButtonStyle, surface: CallSurface = CallDarkSurface, onDelete: () -> Unit) {
  CallPill(if (ask.asks) TAP_TO_DELETE else "Delete", { ask.tap(onDelete) }, icon = "trash",
      style = if (ask.asks) CallButtonStyle.BAD else calm, size = CallButtonSize.SM, surface = surface,
      roomFor = ask.roomFor(currentLayoutClass()))
}

internal const val TAP_TO_DELETE = "Tap to delete"
