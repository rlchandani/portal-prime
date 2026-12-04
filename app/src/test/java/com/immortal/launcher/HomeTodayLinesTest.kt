package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Today's to-do row counts the shared household list, the one the widget ticks, not the retired TodoStore. */
class HomeTodayLinesTest {
  private fun item(id: String, done: Boolean, removed: Boolean = false): HouseholdItem {
    val s = Stamp(10L, "portal")
    return HouseholdItem(id, TextReg(id, s, 0L), Reg(done, s), Reg(id.length.toDouble(), s), s,
        removal = if (removed) Removal(true, Stamp(20L, "portal"), 20L) else null)
  }

  private fun list(vararg items: HouseholdItem) = HouseholdListState(items.associateBy { it.id })

  @Test fun countsOnlyOpenLiveHouseholdItems() {
    val state = list(item("milk", false), item("eggs", true), item("bread", false), item("gone", false, removed = true))
    assertEquals(2, HomeTodayLines.openToDos(state))
  }

  @Test fun tickingAnItemLowersTheCount() {
    assertEquals(1, HomeTodayLines.openToDos(list(item("milk", true), item("bread", false))))
    assertEquals(0, HomeTodayLines.openToDos(list(item("milk", true), item("bread", true))))
  }

  @Test fun rowTextHidesAtZeroAndPluralises() {
    assertNull(HomeTodayLines.toDoRow(0))
    assertEquals("1 to-do", HomeTodayLines.toDoRow(1))
    assertEquals("3 to-dos", HomeTodayLines.toDoRow(3))
  }
}
