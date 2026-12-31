/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the lines of [WaitTimes] say, that they hold numbers only, and that each group of requests writes one at most. */
class WaitTimesTest {
  private val lines = mutableListOf<String>()
  private var now = 1_000L

  private fun assertNumbersOnly(line: String) =
      assertTrue(line, Regex("[a-z]+_ready( [a-z_]+=[0-9]+)+").matches(line))

  @Test fun everyLineIsAFixedWordAndNumbers() {
    listOf(WaitTimes.playlist(200, 4, 813), WaitTimes.suggestions(8, 120), WaitTimes.histories(8, 14, 7, 90, 300, 620))
        .forEach(::assertNumbersOnly)
  }

  // ---- search suggestions ----

  @Test fun suggestionsAreOneLineForEachRequestAndNoneFromMemory() {
    val ask = { _: String -> now += 120; listOf("private words", "more private words") }
    repeat(2) { YtQueryCompletions.fetch("waittimes words", nowMs = 5_000L, ask = ask, elapsedMs = { now }, log = lines::add) }
    assertEquals(listOf("suggestions_ready rows=2 ms=120"), lines)
    assertNumbersOnly(lines.single())
  }

  @Test fun anEmptyTextAsksNothingAndWritesNothing() {
    YtQueryCompletions.fetch("  ", ask = { throw IOException("never asked") }, elapsedMs = { now }, log = lines::add)
    assertEquals(emptyList<String>(), lines)
  }

  // ---- Home Assistant's day lines ----

  private val answers = mutableMapOf<String, CompletableDeferred<List<Float>>>()
  // Unconfined: everything runs on the test's own thread, up to the next answer it waits for.
  private val queue = HaHistoryQueue(CoroutineScope(Dispatchers.Unconfined),
      fetch = { id -> CompletableDeferred<List<Float>>().also { answers[id] = it }.await() },
      store = { _, _ -> }, nowMs = { now }, log = lines::add)

  private fun answer(id: String, at: Long, vararg values: Float) {
    now = at
    answers.getValue(id).complete(values.toList())
  }

  private fun ids(room: String, count: Int) = (1..count).map { "sensor.$room$it" }

  @Test fun aPageOfDayLinesIsOneLineAfterItsLastAnswer() {
    queue.want(ids("kitchen", 5), sensors = 9)
    answer("sensor.kitchen1", 1_100, 1f)
    queue.want(ids("kitchen", 5), sensors = 9) // the next read of the house changes nothing
    answer("sensor.kitchen2", 1_200, 1f)
    answer("sensor.kitchen3", 1_300) // no history
    answer("sensor.kitchen4", 1_400, 1f)
    assertEquals(emptyList<String>(), lines)
    answer("sensor.kitchen5", 1_450, 1f) // asked at 1,100
    assertEquals(listOf("history_ready asked=5 sensors=9 answered=4 fastest_ms=100 slowest_ms=400 all_ms=450"), lines)
    assertNumbersOnly(lines.single())
    queue.want(ids("kitchen", 5), sensors = 9)
    assertEquals("nothing was asked again", 1, lines.size)
  }

  @Test fun aPageLeftHalfwayWritesNothingAndTheNextOneIsCountedAfresh() {
    queue.want(ids("kitchen", 5), sensors = 5)
    queue.want(ids("office", 1), sensors = 1) // another room while the first still waits
    ids("kitchen", 4).forEach { answer(it, 1_500, 1f) }
    answer("sensor.office1", 1_600, 1f)
    assertEquals("two pages in one group say nothing", emptyList<String>(), lines)
    queue.want(ids("bath", 1), sensors = 2)
    answer("sensor.bath1", 1_680, 1f)
    assertEquals(listOf("history_ready asked=1 sensors=2 answered=1 fastest_ms=80 slowest_ms=80 all_ms=80"), lines)
  }
}
