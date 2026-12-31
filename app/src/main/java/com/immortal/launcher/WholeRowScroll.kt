/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.animation.core.animate
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Where a scrolling list of rows with [heights], [gap] apart, may rest in [room], so that its lower edge never cuts a row.
 * Rows may differ in height. All in pixels. Pure.
 */
internal data class WholeRows(val heights: List<Int>, val gap: Int, val room: Int) {
  private val tops: List<Int> = heights.runningFold(0) { top, height -> top + height + gap }.dropLast(1)
  private val total: Int = if (heights.isEmpty()) 0 else tops.last() + heights.last()

  /** The last place to rest: the first row from which all the others fit, or the end of a last row higher than the room. */
  private val lastStop: Int = tops.firstOrNull { total - it <= room } ?: maxOf(0, total - room)

  /** Each row's top; of a row higher than the room its end too, so that all of it can be read. */
  private val stops: List<Int> = (tops.zip(heights).flatMap { (top, height) -> listOf(top, top + maxOf(0, height - room)) }
      .filter { it < lastStop } + lastStop).distinct()

  /** The height of the list with the space below it that lets it scroll as far as [lastStop]. */
  val contentHeight: Int get() = if (total <= room) total else lastStop + room

  fun rests(offset: Int): Boolean = offset in stops

  /** How much of the room is shown at [offset]: down to the end of the last whole row, all of it when not even one fits. */
  fun shown(offset: Int): Int {
    val end = tops.zip(heights) { top, height -> top + height }.lastOrNull { it <= offset + room } ?: return minOf(room, total)
    return if (end > offset) end - offset else room
  }

  /** How many rows come after the part [shown] at [offset]; 0 at the end. */
  fun below(offset: Int): Int = (offset + shown(offset)).let { end -> tops.count { it >= end } }

  /** The place to rest after the list was moved from [from] to [offset]: the next one in that direction. */
  fun settle(from: Int, offset: Int): Int =
      if (offset > from) stops.firstOrNull { it >= offset } ?: lastStop else stops.lastOrNull { it <= offset } ?: 0
}

/**
 * A scrolling list in the height it is given that never ends in the middle of a row while it rests; every row can still be
 * reached. A finger moves it freely, then it runs on to the next row. Where there is room under the last whole row it says how
 * many come after it; a tap on that moves on by one. [content] gets the height that is there for one row, in pixels.
 */
@Composable
internal fun WholeRowColumn(gap: Dp, content: @Composable (room: Int) -> Unit) {
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val room = constraints.maxHeight
    val scroll = rememberScrollState()
    var rows by remember { mutableStateOf(WholeRows(emptyList(), 0, room)) }
    val usual = ScrollableDefaults.flingBehavior()
    val fling = remember(scroll, usual) { WholeRowFling(usual, { scroll.value }) { rows } }
    // Other headlines have other heights: what rested on a row's edge may now be in the middle of one.
    LaunchedEffect(rows) {
      if (!scroll.isScrollInProgress && !rows.rests(scroll.value)) scroll.scrollTo(rows.settle(scroll.value, scroll.value))
    }
    val below by remember(scroll) {
      derivedStateOf { if (scroll.isScrollInProgress || !rows.rests(scroll.value)) 0 else rows.below(scroll.value) }
    }
    val scope = rememberCoroutineScope()
    // The focus of a remote and a screen reader scroll without a fling, and rows can change during one.
    LaunchedEffect(scroll, fling) {
      snapshotFlow { Triple(rows, scroll.value, scroll.isScrollInProgress) }.collect { (now, at, moving) ->
        if (!moving && !now.rests(at)) {
          delay(FLING_STARTS_MS)
          // In a job of its own: a finger that takes over ends the movement, not this watch.
          if (!scroll.isScrollInProgress) scope.launch { scroll.animateScrollTo(rows.settle(fling.rested, scroll.value)) }.join()
        }
        if (!scroll.isScrollInProgress && rows.rests(scroll.value)) fling.rested = scroll.value
      }
    }
    // The whole card moves the list, also the space under the last whole row and "1 more below". Only this takes the finger: a
    // second scrollable inside would fight it for a list caught while it runs. A screen reader needs the range to scroll it.
    val whole = Modifier.semantics {
      verticalScrollAxisRange = ScrollAxisRange({ scroll.value.toFloat() }, { scroll.maxValue.toFloat() })
    }.scrollable(scroll, Orientation.Vertical, reverseDirection = true, flingBehavior = fling)
    Layout({
      WholeRowList(scroll, gap, room, { rows }, { rows = it }) { content(room) }
      if (below > 0) MoreBelow(below) {
        scope.launch {
          scroll.animateScrollTo(rows.settle(scroll.value, scroll.value + 1))
        }
      }
    }, whole) { parts, limits ->
      val list = parts.first().measure(limits.copy(minHeight = 0))
      val top = list.height + (gap / 2).roundToPx()
      val more = parts.getOrNull(1)?.measure(limits.copy(minHeight = 0))?.takeIf { top + it.height <= room }
      layout(list.width, if (rows.contentHeight > room) room else list.height) {
        list.place(0, 0)
        more?.place(0, top)
      }
    }
  }
}

/** Between the finger leaving and the fling the list stands still for a moment; moving it then would end the fling. */
private const val FLING_STARTS_MS = 100L

/** The rows themselves, as high as the part that is [WholeRows.shown] while they rest. */
@Composable
private fun WholeRowList(
    scroll: ScrollState,
    gap: Dp,
    room: Int,
    rows: () -> WholeRows,
    onRows: (WholeRows) -> Unit,
    content: @Composable () -> Unit,
) {
  Layout(content, Modifier.fillMaxWidth().clipToBounds().layout { list, limits ->
    val placed = list.measure(limits)
    val rests = !scroll.isScrollInProgress && rows().rests(scroll.value)
    layout(placed.width, if (rests) minOf(rows().shown(scroll.value), placed.height) else placed.height) { placed.place(0, 0) }
  }.verticalScroll(scroll, enabled = false)) { parts, limits ->
    val placed = parts.map { it.measure(limits.copy(minHeight = 0)) }
    val now = WholeRows(placed.map { it.height }, gap.roundToPx(), room)
    onRows(now)
    layout(limits.maxWidth, now.contentHeight) {
      var top = 0
      placed.forEach { it.place(0, top); top += it.height + now.gap }
    }
  }
}

/** "1 more below". The word in the heading ("7 more") would lead to the settings, not to the rows. */
@Composable
private fun MoreBelow(count: Int, onMore: () -> Unit) {
  Text("$count more below", color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp, maxLines = 1,
      overflow = TextOverflow.Ellipsis, modifier = Modifier.tvFocusableRow(onClick = onMore))
}

/** The [usual] run-out, then on to the next row's edge in the direction of the whole movement. */
private class WholeRowFling(
    private val usual: FlingBehavior,
    private val offset: () -> Int,
    private val rows: () -> WholeRows,
) : FlingBehavior {
  /** Where the list last came to rest. */
  var rested = 0

  override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
    val left = with(usual) { performFling(initialVelocity) }
    val start = offset()
    val target = rows().settle(rested, start)
    var moved = 0f
    animate(0f, (target - start).toFloat()) { value, _ -> moved += scrollBy(value - moved) }
    rested = offset()
    return left
  }
}
