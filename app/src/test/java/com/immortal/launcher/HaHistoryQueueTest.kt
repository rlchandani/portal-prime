/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which histories are asked for and when, against answers the test gives by hand. */
class HaHistoryQueueTest {
  private val asked = mutableListOf<String>()
  private val answers = mutableMapOf<String, CompletableDeferred<List<Float>>>()
  private val stored = mutableMapOf<String, List<Float>>()
  // Unconfined: everything runs on the test's own thread, up to the next answer it waits for.
  private val scope = CoroutineScope(Dispatchers.Unconfined)
  private val queue = HaHistoryQueue(scope,
      fetch = { id -> asked += id; CompletableDeferred<List<Float>>().also { answers[id] = it }.await() },
      store = { id, values -> stored[id] = values })

  private fun answer(id: String, vararg values: Float) { answers.getValue(id).complete(values.toList()) }
  private fun ids(room: String, count: Int) = (1..count).map { "$room$it" }

  @Test fun `four at a time, each answer makes room for the next, none twice`() {
    queue.want(ids("a", 6))
    assertEquals(ids("a", 4), asked)
    answer("a2", 1f, 2f)
    assertEquals(ids("a", 5), asked)
    answer("a1") // no history: no line, and not asked again
    assertEquals(ids("a", 6), asked)
    queue.want(ids("a", 6)) // the next read of the house
    listOf("a3", "a4", "a5", "a6").forEach { answer(it, 3f) }
    queue.want(ids("a", 6))
    assertEquals(ids("a", 6), asked)
    assertEquals(setOf("a2", "a3", "a4", "a5", "a6"), stored.keys)
    assertEquals(listOf(1f, 2f), stored["a2"])
  }

  @Test fun `another room drops what waits, and it is asked for on the way back`() {
    queue.want(ids("a", 6))
    queue.want(ids("b", 2))
    assertEquals("the four under way still count", ids("a", 4), asked)
    ids("a", 4).forEach { answer(it, 1f) }
    assertEquals(ids("a", 4) + ids("b", 2), asked)
    assertEquals("what was under way is kept", ids("a", 4).toSet(), stored.keys)
    queue.want(ids("a", 6))
    assertEquals(ids("a", 4) + ids("b", 2) + listOf("a5", "a6"), asked)
  }

  @Test fun `once the page is gone nothing more is asked`() {
    queue.want(ids("a", 6))
    scope.cancel()
    ids("a", 4).forEach { answer(it, 1f) }
    assertEquals(ids("a", 4), asked)
    assertEquals(emptySet<String>(), stored.keys)
  }

  @Test fun `Show more asks only for the rest`() {
    queue.want(ids("a", 2))
    ids("a", 2).forEach { answer(it, 1f) }
    queue.want(ids("a", 5))
    assertEquals(ids("a", 5), asked)
  }
}
