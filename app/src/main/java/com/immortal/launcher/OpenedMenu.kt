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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp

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

/**
 * For a heading whose entries open under it, often more of them than fit: after each of the person's [openings] the page scrolls
 * just far enough to show the heading and [below] of what follows. What opens by itself moves nothing, and closing neither.
 */
@Composable
internal fun Modifier.startShownWhenOpened(openings: Int, below: Dp): Modifier {
  val start = remember { BringIntoViewRequester() }
  val own = remember { IntArray(1) } // written in layout, read after it: no state
  val belowPx = with(LocalDensity.current) { below.toPx() }
  ShowOpened(openings) { start.bringIntoView(openedStart(own[0], belowPx)) }
  return bringIntoViewRequester(start).onSizeChanged { own[0] = it.height }
}

/** Calls [show] after each new one of [openings], not for those from before the heading was here: it may go and come back. */
@Composable
internal fun ShowOpened(openings: Int, show: suspend () -> Unit) {
  val before = remember { openings }
  LaunchedEffect(openings) {
    if (openings == before) return@LaunchedEffect
    withFrameNanos { } // measured and placed first
    show()
  }
}

/** From the heading's own top, in pixels: the heading, [ownPx] high, and [belowPx] of what follows. */
internal fun openedStart(ownPx: Int, belowPx: Float): Rect = Rect(0f, 0f, 1f, ownPx + belowPx)
