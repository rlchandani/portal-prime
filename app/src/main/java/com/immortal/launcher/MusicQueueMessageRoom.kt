/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch

/** The list of Up next, as far as the message under it matters. */
internal interface QueueListPlace {
  /** What is in sight, in pixels. */
  val height: Int
  /** The first row in sight and how far it is scrolled. */
  val at: Pair<Int, Int>
  /** Each time a finger begins to scroll. */
  val drags: Flow<Any>
  suspend fun moveBy(px: Float)
  /** With the next layout, so together with a new height. */
  fun toTop()
}

internal class LazyQueueListPlace(private val list: LazyListState) : QueueListPlace {
  override val height: Int get() = list.layoutInfo.viewportSize.height
  override val at: Pair<Int, Int> get() = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
  override val drags: Flow<Any> get() = list.interactionSource.interactions.filterIsInstance<DragInteraction.Start>()
  override suspend fun moveBy(px: Float) { list.scrollBy(px) }
  override fun toTop() = list.requestScrollToItem(0)
}

/**
 * The space that "Removed · Undo" takes under the list of Up next. It stays when the message goes: a list that got higher again
 * would move its songs under a finger about to touch one, and the neighbour would play. Whoever scrolls next gets it back.
 */
@Stable
internal class QueueMessageRoom {
  /** In pixels; 0 before the first message and after scrolling. */
  var kept: Int by mutableIntStateOf(0)
    private set

  private var list: QueueListPlace? = null
  private var up = false
  /** Where the list stood after it was moved for the message. */
  private var place: Pair<Int, Int>? = null

  fun follow(list: QueueListPlace) { this.list = list }

  /** The list is gone, and with it every song to hit. */
  fun leave() { list = null; place = null; kept = 0 }

  fun messageUp() { up = true }

  fun messageGone() { up = false }

  /** The message and its space are [px] high now. */
  fun sized(px: Int) { if (up && px > 0) kept = px }

  fun movedTo(at: Pair<Int, Int>) { place = at }

  fun scrolled() { if (!up) kept = 0 }

  /** "Undo" was touched: a list that stood at the top is there again, with Now playing in sight. One somebody scrolled stays. */
  fun undone() {
    val list = list ?: return
    if (list.at != TOP && list.at != place) return
    up = false
    kept = 0
    place = null
    list.toTop()
  }

  companion object {
    val TOP = 0 to 0
  }
}

/** [keepNext]: the message would hide the only song after the current one, so the list moves up with it. */
@Composable
internal fun FollowQueueMessage(room: QueueMessageRoom, list: QueueListPlace, keepNext: Boolean) {
  DisposableEffect(room, list) {
    room.follow(list)
    onDispose { room.leave() }
  }
  LaunchedEffect(room, list) { list.drags.collect { room.scrolled() } }
  if (!keepNext) return
  LaunchedEffect(room, list) {
    var height = 0
    snapshotFlow { list.height }.collect { now ->
      val by = MusicQueueRoom.moveForMessage(height, now, atTop = list.at == QueueMessageRoom.TOP)
      height = now
      // In a job of its own: a finger on the list ends the movement, not this watch.
      if (by > 0) launch {
        list.moveBy(by.toFloat())
        room.movedTo(list.at)
      }.join()
    }
  }
}
