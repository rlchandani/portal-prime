/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** What the Timers card shows is always whole, and Custom always has its place. */
class TimerCardFitTest {
  /** "1m", "5m", "10m" and "Custom" at font 1, in a card 396 wide inside. */
  private val fixed = listOf(64, 64, 76, 116)
  private val often = listOf(174, 140, 151)

  private fun favourites(room: Int, width: Int = 396, often: List<Int> = this.often) =
      TimerCardFit.favourites(often, fixed, gap = 8, maxWidth = width, lineHeight = 64, room = room)

  @Test fun chipsWrapLikeAFlowRow() {
    assertEquals(listOf(listOf(0, 1), listOf(2, 3, 4, 5), listOf(6)), TimerCardFit.lines(often + fixed, 8, 396))
    assertEquals("exactly full", listOf(listOf(0, 1)), TimerCardFit.lines(listOf(100, 92), 8, 200))
    assertEquals("wider than the card", listOf(listOf(0), listOf(1)), TimerCardFit.lines(listOf(500, 64), 8, 396))
    assertEquals(emptyList<List<Int>>(), TimerCardFit.lines(emptyList(), 8, 396))
  }

  @Test fun onlyAsManyChipsAsLeaveCustomInSight() {
    assertEquals("three lines", 3, favourites(208))
    assertEquals("two lines", 2, favourites(207))
    assertEquals(2, favourites(136))
    assertEquals("one line is for the minutes and Custom", 0, favourites(135))
    assertEquals("not even those fit: the card scrolls as before", 0, favourites(20))
  }

  @Test fun theNarrowColumnKeepsCustomToo() {
    assertEquals(1, favourites(208, width = 262))
    assertEquals(0, favourites(207, width = 262))
  }

  @Test fun withoutChipsNothingChanges() = assertEquals(0, favourites(1_000, often = emptyList()))
}
