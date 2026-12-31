/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The News card one row high never rests on half a headline, and none of them gets out of reach. */
class WholeRowsTest {
  /**
   * The Mini turned, in pixels as measured on the emulator at text size 1.3 (item 212): 61 under the line "From 10:43 AM",
   * a headline of one line 28, 12 between two. Without the line about 78. At 1.0 the letters are 1.3 times smaller.
   */
  private val withLine = 61
  private val withoutLine = 78
  private fun row(lines: Int, font: Float) = (28 * lines * font / 1.3f).roundToInt()

  /** The heights of headlines with these numbers of lines. */
  private fun rows(font: Float, room: Int, vararg lines: Int) = WholeRows(lines.map { row(it, font) }, 12, room)

  @Test fun largeTextUnderTheTimeShowsOneWholeHeadlineInsteadOfOneAndAHalf() {
    // One line each on both widths, then as they wrap on the narrow card.
    assertEquals(28, rows(1.3f, withLine, 1, 1).shown(0))
    assertEquals(28, rows(1.3f, withLine, 1, 2, 1).shown(0))
    assertEquals(56, rows(1.3f, withLine, 2, 1, 1).shown(0))
  }

  @Test fun usualTextUnderTheTimeShowsBothWhole() {
    assertEquals(22 + 12 + 22, rows(1f, withLine, 1, 1).shown(0))
    assertEquals("the second one wraps on the narrow card", 22, rows(1f, withLine, 1, 2).shown(0))
  }

  @Test fun withoutTheTimeWrappedHeadlinesAreNotCutEither() {
    assertEquals(28 + 12 + 28, rows(1.3f, withoutLine, 1, 1).shown(0))
    assertEquals(28, rows(1.3f, withoutLine, 1, 2, 1).shown(0))
    assertEquals(56, rows(1.3f, withoutLine, 2, 2).shown(0))
  }

  @Test fun aListThatFitsIsLeftAlone() {
    val short = rows(1.3f, 300, 1, 2)
    assertEquals(28 + 12 + 56, short.shown(0))
    assertEquals(28 + 12 + 56, short.contentHeight)
    assertEquals(0, WholeRows(emptyList(), 12, 61).shown(0))
    assertEquals(0, WholeRows(emptyList(), 12, 61).contentHeight)
  }

  @Test fun itRunsOnToTheNextRowInTheDirectionOfTheFinger() {
    val list = rows(1.3f, withLine, 1, 1, 1) // tops 0, 40, 80
    assertEquals(40, list.settle(from = 0, offset = 9))
    assertEquals(80, list.settle(from = 40, offset = 41))
    assertEquals(0, list.settle(from = 40, offset = 31))
    assertEquals("not past the end", 80, list.settle(from = 80, offset = 95))
    assertEquals("it stays where it rests", 40, list.settle(from = 40, offset = 40))
  }

  @Test fun aRowHigherThanTheRoomCanBeReadToItsEnd() {
    val list = WholeRows(listOf(100, 28), 12, 61)
    assertEquals(61, list.shown(0))
    assertEquals(39, list.settle(from = 0, offset = 5))
    assertEquals("its end is whole", 61, list.shown(39))
    val last = WholeRows(listOf(28, 100), 12, 61)
    assertEquals(40, last.settle(from = 0, offset = 5))
    assertEquals(140 - 61, last.settle(from = 40, offset = 50))
  }

  @Test fun itCountsTheRowsBelowTheVisiblePartUntilTheEnd() {
    val list = rows(1.3f, withLine, 1, 2, 1) // tops 0, 40, 108
    assertEquals(listOf(2, 1, 0), listOf(0, 40, 108).map(list::below))
    assertEquals("both are there", 0, rows(1.3f, withoutLine, 1, 1).below(0))
    assertEquals(1, rows(1.3f, withoutLine, 1, 1, 1).below(0))
    assertEquals("the end of the last one is still to come, but no other row", 0, WholeRows(listOf(100), 12, 61).below(0))
    assertEquals(0, WholeRows(emptyList(), 12, 61).below(0))
  }

  /** The source line is 19 high at 1.3 with what is above it. */
  @Test fun aHeadlineHigherThanTheCardGivesUpItsSourceThenItsSecondLine() {
    val line = row(1, 1.3f)
    assertEquals(2, NewsRowFit.titleLines(withLine, line))
    assertFalse("two lines and the source don't fit", NewsRowFit.keepsLineUnder(row(2, 1.3f), 19, withLine))
    assertTrue("one line and the source do", NewsRowFit.keepsLineUnder(line, 19, withLine))
    assertTrue("nor is it lost where there is room", NewsRowFit.keepsLineUnder(row(2, 1.3f), 19, withoutLine))
    assertTrue("nor with usual text", NewsRowFit.keepsLineUnder(row(2, 1f), 15, withLine))
    assertEquals("lower still: one whole line", 1, NewsRowFit.titleLines(2 * line - 1, line))
    assertEquals("never none", 1, NewsRowFit.titleLines(line - 1, line))
    assertEquals("a high card keeps two", 2, NewsRowFit.titleLines(400, line))
  }

  /** Every list of up to four headlines with one or two lines, both text sizes, with and without the time, two cards. */
  @Test fun atRestNothingIsCutAndEveryHeadlineIsReached() {
    for (font in listOf(1f, 1.3f)) for (room in listOf(withLine, withoutLine, 166)) for (count in 1..4) for (kinds in 0 until (1 shl count)) {
      val heights = List(count) { row(1 + (kinds shr it and 1), font) }
      val list = WholeRows(heights, 12, room)
      val tops = heights.indices.map { i -> heights.take(i).sum() + 12 * i }
      val case = "text $font, room $room, $heights"
      val seen = mutableSetOf<Int>()
      var at = 0
      while (true) {
        assertTrue(case, list.rests(at) && at in tops)
        assertTrue(case, list.shown(at) in 1..room)
        assertTrue("$case at $at", tops.indices.any { tops[it] + heights[it] == at + list.shown(at) })
        assertTrue(case, at + room <= maxOf(list.contentHeight, room))
        seen += tops.indices.filter { tops[it] >= at && tops[it] + heights[it] <= at + list.shown(at) }
        val next = list.settle(at, at + 1)
        if (next == at) break
        at = next
      }
      assertEquals(case, heights.indices.toSet(), seen)
    }
  }
}
