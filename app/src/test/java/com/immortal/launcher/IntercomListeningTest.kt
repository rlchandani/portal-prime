/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.LanLink.BACK
import com.immortal.launcher.LanLink.LOST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A lost stream is said and sounded at once, tried again for as long as the page is open, and said when it is back. */
class IntercomListeningTest {
  private var now = 0L
  private var open = true
  private val told = mutableListOf<Pair<LanLink, Boolean>>()
  private val waits = mutableListOf<Long>()
  private val first = mutableListOf<Boolean>()

  /** [links]: what each attempt gives: how long it plays, or null for a failed one. The page closes after the last. */
  private fun listen(vararg links: Long?) {
    val left = ArrayDeque(links.toList())
    IntercomListening<Long>({ open }, connect = { if (left.isEmpty()) { open = false; null } else left.removeFirst() },
        play = { now += it }, pause = { waits += it; now += it }, now = { now }, tell = { l, a -> told += l to a }).run { first += it }
  }

  @Test fun aStallIsToldWithASoundAndRetriedUntilItIsBack() {
    listen(60_000L, null, null, 60_000L)
    assertEquals(listOf(true), first)
    assertEquals(listOf(LOST to true, BACK to false, LOST to true), told)
    assertEquals(listOf(1_000L, 2_000L, 5_000L, 1_000L), waits)
  }

  @Test fun itNeverGivesUpWhileThePageIsOpen() {
    listen(60_000L, *arrayOfNulls<Long>(500), 60_000L)
    assertEquals(BACK, told[1].first)
    assertEquals(15_000L, waits.max())
  }

  @Test fun aLinkThatKeepsBreakingSoundsOnceAndKeepsSlowingDown() {
    listen(60_000L, 500L, 500L, 500L, 60_000L)
    assertEquals(listOf(true, false, false, false, true), told.filter { it.first == LOST }.map { it.second })
    assertEquals(listOf(1_000L, 2_000L, 5_000L, 10_000L, 1_000L), waits)
  }

  @Test fun aStreamLostRightAfterTheFirstConnectSoundsToo() {
    listen(100L)
    assertEquals(listOf(LOST to true), told)
  }

  @Test fun aFirstConnectionThatFailsIsOnlyReported() {
    listen(null)
    assertEquals(listOf(false), first)
    assertTrue(told.isEmpty() && waits.isEmpty())
  }

  @Test fun closingThePageSaysNothingMore() {
    IntercomListening<Unit>({ open }, { }, { open = false }, { waits += it }, { now }, { l, a -> told += l to a }).run { first += it }
    assertEquals(listOf(true), first)
    assertTrue(told.isEmpty() && waits.isEmpty())
  }
}
