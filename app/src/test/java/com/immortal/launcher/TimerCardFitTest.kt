/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

  @Test fun aPausedTimerShowsItsTimeOnlyWhereTheNameKeepsItsRoom() {
    assertTrue("the standard card", TimerCardFit.showsPausedTime(396f, 1f))
    assertFalse("its larger font", TimerCardFit.showsPausedTime(396f, 1.3f))
    assertFalse("the narrow column", TimerCardFit.showsPausedTime(262f, 1f))
    assertTrue("two columns at a larger font", TimerCardFit.showsPausedTime(876f, 1.3f))
  }

  /** The standard card at font 1: 108 below the first timer, 45 for a line, 40 for "2 more timers". */
  private fun others(count: Int, room: Int) = TimerCardFit.others(count, line = 45, more = 40, room = room)

  @Test fun everyTimerThatFitsWholeIsShown() {
    assertEquals("no line about more is needed", 2, others(2, 108))
    assertEquals("exactly full", 2, others(2, 90))
    assertEquals("a taller card shows more", 9, others(9, 520))
    assertEquals(0, others(0, 0))
  }

  @Test fun noneIsCutOffAndTheRestIsCounted() {
    assertEquals("one line and \"2 more timers\"", 1, others(3, 108))
    assertEquals("one pixel short of the last", 1, others(2, 89))
    assertEquals("a line would push out the count", 0, others(2, 84))
    assertEquals("no room at all: only the count, and the card scrolls", 0, others(3, -20))
    for (count in 0..19) for (room in 0..900 step 7) {
      val shown = others(count, room)
      val used = shown * 45 + if (shown < count) 40 else 0
      assertEquals("$count timers in $room", true, used <= room || shown == 0)
    }
  }
}
