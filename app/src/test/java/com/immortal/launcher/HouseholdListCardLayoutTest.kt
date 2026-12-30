/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.HouseholdListCardLayout.Count
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The household list card: whole rows, and a last line (sync state, Undo) that always has its place. */
class HouseholdListCardLayoutTest {
  private val heights = listOf(300f, 400f, 500f, 812f)
  private val itemCounts = listOf(0, 1, 4, 5, 40)
  /** One and two Portal+ columns, and the narrow column of the turned small Portal. */
  private val widths = listOf(456f, 936f, 322f)
  private val fontScales = listOf(1f, 1.3f)

  private fun eachCard(check: (String, Float, Float, HouseholdListCardLayout.Fit) -> Unit) {
    for (w in widths) for (h in heights) for (font in fontScales) {
      check("$w x $h at font $font", h, font, HouseholdListCardLayout.fit(w, h, font))
    }
  }

  @Test fun rowsAndTheLastLineNeverExceedTheCard() = eachCard { card, height, font, fit ->
    for (open in itemCounts) for (done in listOf(0, 3, 40)) for (showDone in listOf(false, true)) {
      val shown = HouseholdListCardLayout.shown(open, done, showDone, fit)
      // Added up from the drawn sizes: card padding, heading and its gap; the count; the rows; "and N more".
      val count = when (fit.count) {
        Count.LARGE -> (70f * font + 8f) * fit.scale
        Count.SMALL -> (30f * font + 6f) * fit.scale
        Count.TITLE -> 0f
      }
      val more = if (shown.more > 0) (12f + 26f * font) * fit.scale else 0f
      val used = 60f + 32f + 22f + count + (shown.open + shown.done) * fit.rowDp + more + fit.footerDp
      assertTrue("$card, $open open, $done done: $used", used <= height + 0.01f)
    }
  }

  @Test fun theLastLineHasRoomForUndoWithTwoLinesOfText() = eachCard { card, _, font, fit ->
    val toast = (maxOf(52f, 30f * font + 20f, 52f * font) + 16f) * fit.scale
    assertTrue("$card: ${fit.footerDp}", fit.footerDp >= toast - 0.01f)
  }

  @Test fun aRowHoldsItsTickBoxAndTheJustNowLine() = eachCard { card, _, font, fit ->
    assertTrue("$card: ${fit.rowDp}", fit.rowDp >= 64f - 0.01f)
    assertTrue("$card: ${fit.rowDp}", fit.rowDp >= (36f + 24f) * font * fit.scale - 0.01f)
  }

  @Test fun theNumberOfOpenItemsIsAlwaysSaid() = eachCard { card, _, _, fit ->
    assertTrue(card, fit.count != Count.TITLE)
    assertEquals("Household list", HouseholdListCardLayout.title(40, fit))
  }

  @Test fun oneSlotShowsTwoRowsAtTheApprovedTypeSize() {
    val fit = HouseholdListCardLayout.fit(456f, 400f, 1f)
    assertEquals(2, fit.rows)
    assertEquals(1f, fit.scale, 0.001f)
    assertEquals(Count.LARGE, fit.count)
  }

  @Test fun aTwoSlotCardShowsMoreThanFourItems_andSaysHowManyAreLeft() {
    val fit = HouseholdListCardLayout.fit(456f, 812f, 1f)
    assertEquals(6, fit.rows)
    assertEquals(HouseholdListCardLayout.Shown(open = 6, done = 0, more = 34),
        HouseholdListCardLayout.shown(40, 0, false, fit))
    assertEquals(HouseholdListCardLayout.Shown(open = 6, done = 0, more = 2),
        HouseholdListCardLayout.shown(8, 0, false, fit))
    assertEquals(HouseholdListCardLayout.Shown(open = 6, done = 0, more = 0),
        HouseholdListCardLayout.shown(6, 0, false, fit))
    assertTrue(HouseholdListCardLayout.fit(456f, 812f, 1.3f).rows > 4)
  }

  @Test fun aWiderCardKeepsItsRowsInsteadOfGrowingTheType() {
    val wide = HouseholdListCardLayout.fit(936f, 812f, 1f)
    assertEquals(1f, wide.scale, 0.001f)
    assertEquals(6, wide.rows)
  }

  @Test fun tickedItemsOnlyFillRowsThatAreLeft() {
    val fit = HouseholdListCardLayout.fit(456f, 812f, 1f)
    assertEquals(HouseholdListCardLayout.Shown(4, 2, 0), HouseholdListCardLayout.shown(4, 9, true, fit))
    assertEquals(HouseholdListCardLayout.Shown(4, 0, 0), HouseholdListCardLayout.shown(4, 9, false, fit))
    assertEquals(HouseholdListCardLayout.Shown(6, 0, 0), HouseholdListCardLayout.shown(6, 9, true, fit))
    assertEquals(HouseholdListCardLayout.Shown(0, 1, 0), HouseholdListCardLayout.shown(0, 1, true, fit))
  }

  @Test fun aSeventhItemTakesThePlaceOfAndOneMore() {
    val fit = HouseholdListCardLayout.fit(456f, 812f, 1f)
    assertEquals(HouseholdListCardLayout.Shown(open = 7, done = 0, more = 0),
        HouseholdListCardLayout.shown(7, 9, true, fit))
    assertTrue(60f + 32f + 22f + 78f + 7 * fit.rowDp + fit.footerDp <= 812.01f)
    assertTrue(fit.rowDp >= 64f)
  }

  /** The turned small Portal: a 299 x 190 dp card drawn at 0.75, so 64 dp of the screen is 85 of its dp. */
  @Test fun theSmallestCardAlwaysSaysTheTotal() {
    for (font in listOf(1f, 1.05f, 1.3f)) {
      val fit = HouseholdListCardLayout.fit(299f / 0.75f, 190f / 0.75f, font, touchDp = 64f / 0.75f)
      assertEquals("font $font", 1, fit.rows)
      assertEquals("font $font", Count.TITLE, fit.count)
      assertEquals("font $font", "40 to get", HouseholdListCardLayout.title(40, fit))
      assertEquals("font $font", "Household list", HouseholdListCardLayout.title(0, fit))
      assertTrue("font $font", 114f + fit.rowDp + fit.footerDp <= 190f / 0.75f + 0.01f)
    }
  }

  @Test fun tickBoxesOnDenserCardsNeverOverlap() {
    for (scale in listOf(0.75f, 0.85f)) for (h in heights) for (w in widths) for (font in fontScales) {
      val fit = HouseholdListCardLayout.fit(w, h, font, touchDp = 64f / scale)
      assertEquals(64f, fit.touchDp * scale, 0.01f)
      if (fit.rows > 1) assertTrue("$w x $h at $scale: ${fit.rowDp}", fit.rowDp * scale >= 63.99f)
    }
  }

  @Test fun aSecondTapRightAfterATickIsIgnored() {
    val guard = HouseholdListTapGuard()
    assertTrue(guard.allows(1_000))
    assertTrue(guard.tick(1_000))
    assertFalse(guard.tick(1_200))
    assertFalse(guard.allows(1_399))
    // The ignored tap at 1200 did not start a new wait.
    assertTrue(guard.allows(1_400))
    assertTrue(guard.tick(1_400))
    assertFalse(guard.tick(1_700))
  }

  @Test fun aCardTooSmallForOneRowStillKeepsItsLastLine() {
    val fit = HouseholdListCardLayout.fit(456f, 200f, 1f)
    assertEquals(Count.TITLE, fit.count)
    assertEquals(1, fit.rows)
    assertFalse(fit.moreFits)
    assertTrue(114f + fit.rowDp + fit.footerDp <= 200.01f)
    assertEquals(0f, HouseholdListCardLayout.fit(456f, 40f, 1f).rowDp, 0.001f)
  }

  @Test fun anUnmeasuredCardUsesTheApprovedRows() {
    val fit = HouseholdListCardLayout.fit(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, 1f)
    assertEquals(4, fit.rows)
    assertEquals(88f, fit.rowDp, 0.001f)
    assertTrue(fit.moreFits)
  }
}
