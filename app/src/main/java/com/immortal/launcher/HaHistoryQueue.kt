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
    private val nowMs: () -> Long = MonotonicMs::now,
    /** Gets one line of [WaitTimes] when all lines of a page are there. */
    private val log: (String) -> Unit = {},
) {
  /** Under way or answered, an empty answer included: such a tile just has no line. Never what only waits. */
  private val asked = mutableSetOf<String>()
  private var waiting = emptyList<String>()
  private var running = 0

  /** From the first request of a page until nothing is under way; [changed]: another page came in between. */
  private class Group(val sinceMs: Long, val sensors: Int) {
    var asked = 0
    var answered = 0
    var fastestMs = Long.MAX_VALUE
    var slowestMs = 0L
    var changed = false
  }

  private var group: Group? = null

  /**
   * [ids] are the sensors on the page now. What waited for another page is dropped and asked for when it is wanted again;
   * what is under way finishes and keeps its place in the count. [sensors]: how many the room has, only for [log].
   */
  fun want(ids: List<String>, sensors: Int = ids.size) {
    val wanted = ids.filter { it !in asked }
    if (wanted != waiting) group?.changed = true
    waiting = wanted
    if (group == null && wanted.isNotEmpty()) group = Group(nowMs(), sensors)
    next()
  }

  private fun next() {
    while (running < AT_ONCE && waiting.isNotEmpty()) {
      val id = waiting.first()
      waiting = waiting.drop(1)
      asked += id
      running++
      val page = group
      scope.launch {
        val since = nowMs()
        val values = fetch(id)
        page?.count(nowMs() - since, values.isNotEmpty())
        if (values.isNotEmpty()) store(id, values)
        running--
        next()
        if (running == 0) finish()
      }
    }
  }

  private fun Group.count(ms: Long, hasLine: Boolean) {
    asked++
    if (hasLine) answered++
    fastestMs = minOf(fastestMs, ms)
    slowestMs = maxOf(slowestMs, ms)
  }

  private fun finish() {
    val done = group ?: return
    group = null
    if (!done.changed) {
      log(WaitTimes.histories(done.asked, done.sensors, done.answered, done.fastestMs, done.slowestMs, nowMs() - done.sinceMs))
    }
  }

  companion object { const val AT_ONCE = 4 }
}
