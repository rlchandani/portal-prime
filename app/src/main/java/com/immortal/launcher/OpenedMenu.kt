/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier

/**
 * For a menu that opens under its row in a scrolling list: the list scrolls just far enough to show all of it, or as much as
 * fits. Below the edge a tap on ⋯ seemed to do nothing. Where the menu is in sight anyway nothing moves, nor when it closes.
 */
@Composable
internal fun Modifier.shownWhenOpened(): Modifier {
  val menu = remember { BringIntoViewRequester() }
  ShowOpened { menu.bringIntoView() }
  return bringIntoViewRequester(menu)
}

/** Calls [show] once, when it is first drawn. A finger that scrolls meanwhile ends that, and it isn't tried again. */
@Composable
internal fun ShowOpened(show: suspend () -> Unit) {
  LaunchedEffect(Unit) {
    withFrameNanos { } // measured and placed first
    show()
  }
}
