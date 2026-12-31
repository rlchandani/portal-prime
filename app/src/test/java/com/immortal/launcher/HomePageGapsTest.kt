/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.HomeWidgetStore.HomeWidget
import com.immortal.launcher.HomeWidgetStore.Slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Leaving Customize closes the pages emptied in it, and never a gap somebody chose. */
class HomePageGapsTest {
  private fun w(id: String, page: Int, column: Int = 0) =
      HomeWidget(kind = HomeWidgetStore.KIND_WEATHER, customId = id, slot = Slot(page, column, 0))
  private fun pagesAfter(gaps: HomePageGaps, widgets: List<HomeWidget>): List<Int>? {
    gaps.seen(widgets)
    return HomeSlots.closeEmptyPages(widgets, gaps.kept)?.widgets?.map { it.slot!!.page }
  }

  private val a = w("a", 0)
  private val b = w("b", 1)
  private val c = w("c", 2)

  @Test fun aGapThatWasThereStaysWhateverElseIsEdited() {
    val start = listOf(a, c)
    assertNull("nothing edited", pagesAfter(HomePageGaps(start), start))
    val moved = listOf(a.copy(slot = Slot(0, 2, 0)), c)
    assertNull(pagesAfter(HomePageGaps(start).apply { edited(moved) }, moved))
    // Even after a widget was put there and taken away again.
    val gaps = HomePageGaps(start)
    gaps.edited(listOf(a.copy(slot = Slot(1, 0, 0)), c)); gaps.edited(start)
    assertNull(pagesAfter(gaps, start))
  }

  @Test fun aPageEmptiedHereCloses_andAnOlderGapDoesNot() {
    assertEquals(listOf(0, 1), pagesAfter(HomePageGaps(listOf(a, b, c)).apply { edited(listOf(a, c)) }, listOf(a, c)))
    val far = w("far", 4)
    // Pages 1, 2, 3 and 5: page 4 was a gap; page 2 is emptied.
    val left = listOf(a, c, far)
    assertEquals(listOf(0, 1, 3), pagesAfter(HomePageGaps(listOf(a, b, c, far)).apply { edited(left) }, left))
  }

  @Test fun aLayoutFromAPhoneMeanwhileKeepsItsGaps() {
    val gaps = HomePageGaps(listOf(a, b, c)).apply { edited(listOf(a, c)) }
    assertNull(pagesAfter(gaps, listOf(a, w("other", 2))))
    // One that only adds a widget further on: its own gap stays, too.
    val start = listOf(a)
    assertNull(pagesAfter(HomePageGaps(start), start + c))
  }

  @Test fun undoAfterDoneBringsTheClosedPageBack() {
    val before = listOf(a, b, c)
    val carried = listOf(a, b.copy(slot = Slot(2, 1, 0)), c)
    val undo = HomeWidgetCarry.Undo(before, carried, "Weather", page = 2)
    val closed = HomeSlots.closeEmptyPages(carried, emptySet())!!
    val now = undo.afterClosing(carried, closed, emptySet())
    assertEquals("accepted only while this is the saved layout", closed.widgets, now.after)
    assertEquals(before, now.before)
    assertEquals("Weather moved to page 2", now.text)
    assertEquals("an Undo that was already stale stays so", undo, undo.afterClosing(before, closed, emptySet()))
  }

  @Test fun addingAWidgetDoesNotMakeAnEmptiedPageMeant() {
    val gaps = HomePageGaps(listOf(a, b, c)).apply { edited(listOf(a, c)) }
    assertEquals(listOf(0, 1, 0), pagesAfter(gaps, listOf(a, c, w("new", 0, column = 1))))
  }
}
