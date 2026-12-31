/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Asks for the sensors' day lines, [AT_ONCE] at a time and each sensor once. Main thread only; [fetch] does its own
 * switching. Unit-tested ([HaHistoryQueueTest]).
 */
internal class HaHistoryQueue(
    private val scope: CoroutineScope,
    private val fetch: suspend (String) -> List<Float>,
    private val store: (String, List<Float>) -> Unit,
) {
  /** Under way or answered, an empty answer included: such a tile just has no line. Never what only waits. */
  private val asked = mutableSetOf<String>()
  private var waiting = emptyList<String>()
  private var running = 0

  /**
   * [ids] are the sensors on the page now. What waited for another page is dropped and asked for when it is wanted again;
   * what is under way finishes and keeps its place in the count.
   */
  fun want(ids: List<String>) {
    waiting = ids.filter { it !in asked }
    next()
  }

  private fun next() {
    while (running < AT_ONCE && waiting.isNotEmpty()) {
      val id = waiting.first()
      waiting = waiting.drop(1)
      asked += id
      running++
      scope.launch {
        val values = fetch(id)
        if (values.isNotEmpty()) store(id, values)
        running--
        next()
      }
    }
  }

  companion object { const val AT_ONCE = 4 }
}
