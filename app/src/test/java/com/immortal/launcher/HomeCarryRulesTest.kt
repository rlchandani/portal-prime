package com.immortal.launcher

import com.immortal.launcher.HomeWidgetStore.Slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Drag a widget across Home pages at the screen edge (owner-approved mock h5, 2026-12-04). */
class HomeCarryRulesTest {
  private val width = 1920f
  private val band = 56f

  @Test fun holdingAtTheRightEdgeForHalfASecondTurnsThePage() {
    val dwell = HomeCarryRules.EdgeDwell()
    assertEquals(0, dwell.feed(1900f, width, band, 0, canLeft = false, canRight = true))
    assertEquals(0, dwell.feed(1905f, width, band, 499, canLeft = false, canRight = true))
    assertEquals(1, dwell.feed(1905f, width, band, 500, canLeft = false, canRight = true))
    // It fires once; staying put doesn't flip page after page.
    assertEquals(0, dwell.feed(1905f, width, band, 900, canLeft = false, canRight = true))
  }

  @Test fun leavingTheBandResetsAndItRearmsForTheNextPage() {
    val dwell = HomeCarryRules.EdgeDwell()
    dwell.feed(1900f, width, band, 0, false, true)
    assertEquals(0, dwell.feed(900f, width, band, 300, false, true))
    assertEquals(0, dwell.feed(1900f, width, band, 400, false, true))
    assertEquals(0, dwell.feed(1900f, width, band, 899, false, true))
    assertEquals(1, dwell.feed(1900f, width, band, 900, false, true))
    // After firing, leaving the band re-arms it.
    dwell.feed(900f, width, band, 1000, true, true)
    dwell.feed(10f, width, band, 1100, true, true)
    assertEquals(-1, dwell.feed(10f, width, band, 1600, true, true))
  }

  @Test fun anEdgeWithNoPageBeyondItNeverFires() {
    val dwell = HomeCarryRules.EdgeDwell()
    dwell.feed(10f, width, band, 0, canLeft = false, canRight = true)
    assertEquals(0, dwell.feed(10f, width, band, 2_000, canLeft = false, canRight = true))
  }

  @Test fun theDropLandsInTheSlotUnderTheCardWhenItFits() {
    // A 1x1 card (1 column, 2 half-rows) on a 480 x 260 step grid; its top-left near column 3, row 1.
    val spots = listOf(Slot(1, 3, 0), Slot(1, 1, 1), Slot(1, 2, 1), Slot(1, 3, 1), Slot(0, 0, 0))
    assertEquals(Slot(1, 3, 1), HomeCarryRules.dropSlot(cardLeft = 1450f, cardTop = 530f, columnStep = 480f,
        rowStep = 260f, columns = 1, halfRows = 2, page = 1, spots = spots))
  }

  @Test fun aTakenSpotFallsBackToTheNearestFreeOneOnThatPage() {
    val spots = listOf(Slot(1, 3, 0), Slot(1, 1, 1), Slot(0, 0, 0))
    // Over column 0, row 1 (taken by World clock): the nearest free spot on page 1 is column 1, row 1.
    assertEquals(Slot(1, 1, 1), HomeCarryRules.dropSlot(10f, 530f, 480f, 260f, 1, 2, page = 1, spots = spots))
  }

  @Test fun aFullPageRefusesTheDrop() {
    assertNull(HomeCarryRules.dropSlot(10f, 10f, 480f, 260f, 1, 2, page = 1, spots = listOf(Slot(0, 2, 1))))
  }

  @Test fun theCardIsClampedOntoTheGrid() {
    val spots = listOf(Slot(1, 3, 0), Slot(1, 3, 1))
    assertEquals(Slot(1, 3, 1), HomeCarryRules.dropSlot(2_400f, 900f, 480f, 260f, 1, 2, 1, spots))
  }
}
