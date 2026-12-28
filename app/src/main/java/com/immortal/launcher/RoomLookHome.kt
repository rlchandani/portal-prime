/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState

/**
 * Is Home showing itself, with nothing open on it? Home answers when it is asked, so this recomposes nothing. No answer
 * counts as no. Main thread.
 */
internal object RoomLookHome {
  private var asked: (() -> Boolean)? = null

  fun shown(nothingOpen: () -> Boolean) { asked = nothingOpen }

  /** An older Home that goes away later leaves the newer one's answer alone. */
  fun gone(nothingOpen: () -> Boolean) { if (asked === nothingOpen) asked = null }

  fun free(): Boolean = runCatching { asked?.invoke() }.getOrNull() == true
}

/** Home's answer for [RoomLookHome], for as long as Home is composed. */
@Composable
internal fun RoomLookHomeReport(nothingOpen: () -> Boolean) {
  val latest = rememberUpdatedState(nothingOpen)
  DisposableEffect(Unit) {
    val answer: () -> Boolean = { latest.value() }
    RoomLookHome.shown(answer)
    onDispose { RoomLookHome.gone(answer) }
  }
}
