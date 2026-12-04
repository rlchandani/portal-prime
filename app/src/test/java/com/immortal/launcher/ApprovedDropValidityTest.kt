package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dragging a widget checks whether it fits only when the target cell changes, not every frame. */
class ApprovedDropValidityTest {
  @Test fun sameTargetIsCheckedOnce() {
    val memo = ApprovedDropValidity()
    var calls = 0
    val check: (String, Int, Int) -> Boolean = { _, _, _ -> calls++; true }
    repeat(60) { assertTrue(memo.fits(ApprovedDropTarget("a", 1, 0), check)) }
    assertEquals(1, calls)
  }

  @Test fun newTargetIsCheckedAgain() {
    val memo = ApprovedDropValidity()
    val seen = mutableListOf<Triple<String, Int, Int>>()
    val check: (String, Int, Int) -> Boolean = { k, c, r -> seen += Triple(k, c, r); c == 0 }
    assertTrue(memo.fits(ApprovedDropTarget("a", 0, 0), check))
    assertFalse(memo.fits(ApprovedDropTarget("a", 2, 0), check))
    assertFalse(memo.fits(ApprovedDropTarget("a", 2, 0), check))
    assertTrue(memo.fits(ApprovedDropTarget("a", 0, 0), check))
    assertEquals(listOf(Triple("a", 0, 0), Triple("a", 2, 0), Triple("a", 0, 0)), seen)
  }

  @Test fun resetForgetsTheLastAnswer() {
    val memo = ApprovedDropValidity()
    var calls = 0
    val check: (String, Int, Int) -> Boolean = { _, _, _ -> calls++; true }
    memo.fits(ApprovedDropTarget("a", 1, 1), check)
    memo.reset()
    memo.fits(ApprovedDropTarget("a", 1, 1), check)
    assertEquals(2, calls)
  }
}
