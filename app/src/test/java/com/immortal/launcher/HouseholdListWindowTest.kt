/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which rows of the long household list are built, where a dragged one lands, and what each row is given. */
class HouseholdListWindowTest {
  private val screen = 800
  private val rowPx = 100f
  private val none = IntRange.EMPTY

  private fun near(scroll: Int, top: Int, rows: Int) = HouseholdListWindow.near(scroll, top, screen, rowPx, rows)

  @Test fun everyRowOnScreenIsBuiltAtEveryScrollPlace() {
    for (cols in 1..2) for (size in listOf(1, 2, 7, 20, 201, 600)) for (top in listOf(0, 90, 3_000)) {
      val rows = HouseholdListWindow.rowCount(size, cols)
      for (scroll in 0..(top + rows * 100) step 37) {
        val built = HouseholdListWindow.build(size, cols, near(scroll, top, rows), none, -1).toSet()
        for (index in 0 until size) {
          val y = top + (index % rows) * 100
          if (y + 100 > scroll && y < scroll + screen) assertTrue("cols=$cols size=$size top=$top scroll=$scroll item=$index", index in built)
        }
      }
    }
  }

  @Test fun aLongListBuildsAboutThreeScreensHoweverLongItIs() {
    for (cols in 1..2) {
      val rows = HouseholdListWindow.rowCount(600, cols)
      for (scroll in 0..rows * 100 step 250) {
        val built = HouseholdListWindow.build(600, cols, near(scroll, 0, rows), none, -1)
        assertTrue("cols=$cols scroll=$scroll built=${built.size}", built.size <= cols * 26)
      }
    }
  }

  @Test fun oneScreenExtraIsBuiltOnBothSides() {
    assertEquals(0..16, near(scroll = 0, top = 0, rows = 300))
    assertEquals(12..36, near(scroll = 2_000, top = 0, rows = 300))
    assertEquals("the Done part starts further down", 2..26, near(scroll = 2_000, top = 1_000, rows = 300))
  }

  @Test fun aGridFurtherAwayThanAScreenBuildsNothing() {
    assertTrue(near(scroll = 0, top = 5_000, rows = 50).isEmpty())
    assertTrue(near(scroll = 9_000, top = 0, rows = 50).isEmpty())
  }

  @Test fun itemsRunDownTheColumns() {
    // 7 items in 2 columns: 0..3, then 4..6.
    assertEquals(listOf(1, 2, 5, 6), HouseholdListWindow.build(7, 2, 1..2, none, -1))
    assertEquals("the second column is shorter", listOf(3), HouseholdListWindow.build(7, 2, 3..3, none, -1))
    assertEquals(listOf(1, 2), HouseholdListWindow.build(7, 1, 1..2, none, -1))
  }

  @Test fun theDraggedRowAndTheRemotesNeighboursStayBuiltFarAway() {
    val rows = HouseholdListWindow.rowCount(200, 2)
    val focus = HouseholdListWindow.around(150, rows) // row 50 of the second column
    assertEquals(47..53, focus)
    val built = HouseholdListWindow.build(200, 2, 0..5, focus, dragged = 99)
    assertTrue(built.containsAll((47..53).toList() + (147..153).toList() + 99))
    assertEquals("each row once, in list order", built.distinct().sorted(), built)
    assertEquals(0..3, HouseholdListWindow.around(0, rows))
    assertEquals(96..99, HouseholdListWindow.around(199, rows))
    assertTrue(HouseholdListWindow.around(-1, rows).isEmpty())
  }

  private fun drop(index: Int, columns: Int, rowsDown: Int, size: Int = 200, cols: Int = 2) =
      HouseholdListWindow.dropIndex(index, columns * 440f, rowsDown * rowPx, 440f, rowPx, size, cols)

  @Test fun aDraggedRowLandsWhereItIsLetGoAlsoOverUnbuiltRows() {
    assertEquals("a small slip stays", 5, HouseholdListWindow.dropIndex(5, 20f, 30f, 440f, rowPx, 200, 2))
    assertEquals("first", 0, drop(80, columns = 0, rowsDown = -90))
    assertEquals("other column", 105, drop(5, columns = 1, rowsDown = 0))
    assertEquals("back again", 5, drop(105, columns = -1, rowsDown = 0))
    assertEquals("last", 199, drop(5, columns = 1, rowsDown = 500))
    assertEquals("below a shorter second column", 6, drop(0, columns = 1, rowsDown = 3, size = 7))
    assertEquals("one column has no side", 9, drop(2, columns = 1, rowsDown = 7, size = 20, cols = 1))
  }

  private val now = 1_800_000_000_000L
  private fun item(done: Boolean = false, addedAt: Long = now - 10_000, tickedAt: Long = addedAt): HouseholdItem {
    val added = Stamp(addedAt, "Den")
    return HouseholdItem("h000000000000001", TextReg("Milk", added, 0L), Reg(done, Stamp(tickedAt, "Kitchen")), Reg(0.0, added), added)
  }

  private fun line(item: HouseholdItem, at: Long = now, sync: HouseholdListSyncState = HouseholdListSyncState(), showWho: Boolean = true) =
      HouseholdRowLine.of(item, sync, at, use24 = false, showWho = showWho)

  @Test fun aScrollStepWorksOutOnlyTheNewRowsLines() {
    val items = (0 until 200).map { item().copy(id = "h%015x".format(it)) }
    val made = mutableListOf<String>()
    val lines = HouseholdRowLines { item, sync, at, use24, showWho -> made += item.id; HouseholdRowLine.of(item, sync, at, use24, showWho) }
    val sync = HouseholdListSyncState()
    fun pass(scroll: Int, list: List<HouseholdItem> = items, at: Long = now): List<String> {
      made.clear()
      HouseholdListWindow.build(200, 2, near(scroll, 0, 100), none, -1).forEach { lines.line(list[it], sync, at, use24 = false, showWho = true) }
      return made.toList()
    }
    assertEquals("rows 2..26 in both columns", 50, pass(1_000).size)
    assertEquals("one row further, in both columns", listOf(items[27].id, items[127].id), pass(1_100))
    assertEquals("nothing to do for the same rows", emptyList<String>(), pass(1_100))
    val ticked = items.toMutableList().also { it[20] = it[20].copy(done = Reg(true, Stamp(now, "Kitchen"))) }
    assertEquals("a tick changes one line", listOf(items[20].id), pass(1_100, ticked))
    assertEquals("a passing second can change every line", 50, pass(1_100, ticked, at = now + 1_000).size)
    val before = java.util.TimeZone.getDefault()
    try {
      java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Kolkata".takeIf { it != before.id } ?: "UTC"))
      assertEquals("so does another time zone", 50, pass(1_100, ticked, at = now + 1_000).size)
    } finally { java.util.TimeZone.setDefault(before) }
  }

  @Test fun rowsAreThereInTheSameFrameAfterManyWentAtOnce() {
    val oldScroll = 300 * 100 - screen // at the end of 300 rows
    for (left in listOf(1, 5, 30, 200)) {
      val place = HouseholdListWindow.within(oldScroll, left, rowPx)
      val built = near(place, top = 0, rows = left)
      val firstShown = (left - screen / 100).coerceAtLeast(0) // the new end of the list
      assertTrue("left=$left built=$built", (firstShown until left).all { it in built })
    }
    assertEquals("an ordinary place is untouched", 2_000, HouseholdListWindow.within(2_000, 300, rowPx))
  }

  @Test fun aPassingSecondLeavesARowAsItWas() {
    assertEquals(line(item()), line(item(), at = now + 1_000))
    assertNotEquals("a minute later it no longer says just now", line(item()), line(item(), at = now + 60_000))
  }

  @Test fun theLineSaysWhatItDidBefore() {
    assertEquals(HouseholdRowLine("Den, just now", HouseholdRowLine.Tone.PLAIN), line(item()))
    assertEquals(HouseholdRowLine("Ticked by Kitchen, just now", HouseholdRowLine.Tone.PLAIN), line(item(done = true)))
    assertEquals(HouseholdRowLine(null, HouseholdRowLine.Tone.PLAIN), line(item(), showWho = false))
    val arrived = HouseholdListSyncState(arrivals = mapOf(item().id to HouseholdListSyncState.Arrival(now, whileOffline = false)))
    assertEquals("news shows with the setting off too", HouseholdRowLine("Just now, Den", HouseholdRowLine.Tone.FRESH),
        line(item(), sync = arrived, showWho = false))
    val edited = item().copy(alt = AltText("Oat milk", "Phone", now - 5_000))
    val note = line(edited, showWho = false)
    assertEquals(HouseholdRowLine.Tone.NOTE, note.tone)
    assertEquals(HouseholdListNotes.note(edited)?.text, note.text)
  }
}
