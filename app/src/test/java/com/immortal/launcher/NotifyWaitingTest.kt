/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Messages that arrive during a smoke, leak, gas or CO takeover, or were on screen when it began. */
class NotifyWaitingTest {
  private fun item(title: String, at: Long, duration: Int = 6) =
      NotifyWaiting.Item(NotifyPayload.parse("""{"title":"$title","duration":$duration}""")!!, null, at)

  private fun queue(vararg items: NotifyWaiting.Item) = items.fold(NotifyWaiting()) { q, i -> q.add(i).first }

  /** Shows everything left at [now], in order. */
  private fun drain(from: NotifyWaiting, now: Long): List<String> {
    var q = from
    return generateSequence { q.next(now).also { q = it.rest }.item?.spec?.title }.toList()
  }

  @Test fun everyWaitingMessageShowsOldestFirst() {
    assertEquals(listOf("a", "b", "c"), drain(queue(item("a", 1), item("b", 2), item("c", 3)), 10))
  }

  @Test fun theMessageTheTakeoverCoveredComesBackBeforeLaterOnes() {
    assertEquals(listOf("covered", "later"), drain(queue(item("later", 5), item("covered", 1)), 10))
  }

  @Test fun oneThatNeedsATapComesLastAndNeverHoldsUpTheRest() {
    assertEquals(listOf("a", "b", "tap"), drain(queue(item("tap", 1, duration = 0), item("a", 2), item("b", 3)), 10))
  }

  @Test fun aFullTenMinuteTakeoverLosesNothing() {
    assertEquals(listOf("a"), drain(queue(item("a", 0)), 10 * 60_000L))
  }

  @Test fun oldNewsIsLeftOutButCountedAndATapMessageIsKept() {
    val next = queue(item("old", 0), item("tap", 0, duration = 0)).next(NotifyWaiting.MAX_WAIT_MS)
    assertEquals("tap", next.item?.spec?.title)
    assertEquals(1, next.expired)
    assertNull(next.rest.next(NotifyWaiting.MAX_WAIT_MS).item)
  }

  @Test fun timeBehindTakeoversIsNotHeldAgainstAMessageForUpToAnHour() {
    val min = 60_000L
    val q = queue(item("before", 0), item("during", 20 * min)).held(10 * min, 40 * min)
    assertEquals(listOf(30 * min, 20 * min), q.items.map { it.behindMs })
    assertEquals(listOf("before", "during"), drain(q, 44 * min))
    assertEquals("15 minutes of its own", listOf("during"), drain(q, 45 * min))
    val long = queue(item("a", 0)).held(0, 59 * min)
    assertEquals(listOf("a"), drain(long, 60 * min - 1))
    assertEquals("an hour in all", emptyList<String>(), drain(long.held(59 * min, 60 * min), 60 * min))
  }

  @Test fun aFullQueueDropsTheOldestTimedMessageAndCountsIt() {
    var q = queue(item("tap", 0, duration = 0))
    var dropped = 0
    for (i in 1..NotifyWaiting.MAX) q.add(item("m$i", i.toLong())).let { q = it.first; dropped += it.second }
    assertEquals(1, dropped)
    assertEquals((2..NotifyWaiting.MAX).map { "m$it" } + "tap", drain(q, 10))
  }

  @Test fun aMessageThatWaitedIsMarkedSoANewerOneOnlyInterruptsIt() {
    assertTrue(queue(item("a", 1)).next(2).item!!.late)
  }
}
