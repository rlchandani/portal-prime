/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** To-do migration edge cases: junk text, re-runs, clock sanity, and multi-Portal summary wording. */
class HouseholdListMigrationCoverageTest {
  private val now = 1_800_000_000_000L

  private fun todo(text: String, done: Boolean = false, created: Long = now - 5_000) =
      TodoStore.TodoItem("id-$text", text, done, created)

  private fun migrate(s: HouseholdListState, portal: String, vararg todos: TodoStore.TodoItem) =
      HouseholdListMigration.migrate(s, todos.toList(), portal, now)

  @Test fun blankTodosAreSkippedAndLongOnesAreClipped() {
    val s = migrate(HouseholdListState(), "Den", todo("   "), todo("\t\n"), todo("  Buy   milk  "), todo("x".repeat(80)))
    assertEquals(setOf("Buy milk", "x".repeat(HouseholdListText.MAX_TEXT)), s.live().map { it.text.value }.toSet())
  }

  @Test fun rerunningForTheSamePortalChangesNothing() {
    val once = migrate(HouseholdListState(), "Den", todo("Eggs"))
    assertSame(once, migrate(once, "Den", todo("eggs")))
  }

  @Test fun createdTimeOutsideTheSaneRangeFallsBackToNow() {
    val s = migrate(HouseholdListState(), "Den", todo("Future", created = now + 1), todo("Zero", created = 0), todo("Past", created = 42))
    assertEquals(now, s.liveByText("Future")!!.added.at)
    assertEquals(now, s.liveByText("Zero")!!.added.at)
    assertEquals(42L, s.liveByText("Past")!!.added.at)
    assertEquals(now, migrate(HouseholdListState(), "Den", todo("Edge", created = now)).liveByText("Edge")!!.added.at)
  }

  @Test fun doneTodosStayDone() {
    assertTrue(migrate(HouseholdListState(), "Den", todo("Stamps", done = true)).live().single().done.value)
  }

  private val shipped = HouseholdListMigration.SHIPPED_MS

  private fun late(s: HouseholdListState, vararg todos: TodoStore.TodoItem) =
      HouseholdListMigration.migrateLate(s, todos.toList(), "Den", now)

  @Test fun itemsTypedInSettingsAfterTheMigrationAreBroughtOver() {
    val eggs = todo("Eggs", created = shipped + 100)
    val s = late(migrate(HouseholdListState(), "Den", eggs), eggs, todo("Milk", created = shipped + 200), todo("Stamps", done = true, created = shipped + 300))
    assertEquals(setOf("Eggs", "Milk", "Stamps"), s.live().map { it.text.value }.toSet())
    assertTrue(s.liveByText("Stamps")!!.done.value)
  }

  @Test fun bringingLateItemsOverTwiceOrOverASharedOneMakesNoDuplicates() {
    val first = migrate(HouseholdListState(), "Den", todo("Eggs", created = shipped + 100))
    val shared = HouseholdListOps.add(first, "milk", "Attic", shipped + 150).state
    val todos = arrayOf(todo("Eggs", created = shipped + 100), todo("Milk", created = shipped + 200), todo("Jam", created = shipped + 300))
    val once = late(shared, *todos)
    assertEquals(3, once.live().size)
    assertEquals(3, late(once, *todos).live().size)
  }

  @Test fun whatTheHouseholdRemovedSinceStaysGone() {
    val eggs = todo("Eggs", created = shipped + 100); val jam = todo("Jam", created = shipped + 120)
    var s = migrate(HouseholdListState(), "Den", eggs, jam)
    s = HouseholdListOps.remove(s, HouseholdListText.idFor("Eggs"), "Den", shipped + 500).state
    // Pruned long ago: the household list no longer knows Eggs at all.
    val pruned = HouseholdListState(s.items - HouseholdListText.idFor("Eggs"))
    assertEquals(listOf("Jam"), late(s, eggs, jam).live().map { it.text.value })
    assertEquals(listOf("Jam"), late(pruned, eggs, jam).live().map { it.text.value })
  }

  @Test fun anItemRenamedOnTheHouseholdListIsNotDoubled() {
    val eggs = todo("Eggs", created = shipped + 100)
    var s = migrate(HouseholdListState(), "Den", eggs)
    s = HouseholdListOps.rename(s, HouseholdListText.idFor("Eggs"), "Brown eggs", "Den", shipped + 500).state
    assertEquals(listOf("Brown eggs"), late(s, eggs).live().map { it.text.value })
  }

  @Test fun anItemTypedAgainAfterItsRemovalComesOver() {
    val jam = todo("Jam", created = shipped + 50)
    var s = HouseholdListOps.add(migrate(HouseholdListState(), "Den", jam), "Milk", "Attic", shipped + 100).state
    s = HouseholdListOps.remove(s, HouseholdListText.idFor("Milk"), "Attic", shipped + 200).state
    assertEquals(setOf("Jam", "Milk"), late(s, jam, todo("Milk", created = shipped + 300)).live().map { it.text.value }.toSet())
  }

  @Test fun anItemOlderThanTheFirstMigrationNeverComesBack() {
    // Everything carried over has since been removed and its removal records have expired.
    val old = todo("Eggs", created = shipped - 1)
    assertEquals(listOf("Milk"), late(HouseholdListState(), old, todo("Milk", created = shipped + 1)).live().map { it.text.value })
  }

  @Test fun aMigratedTextTypedAgainDoesNotHideWhatWasTypedBefore() {
    val eggs = todo("Eggs", created = shipped + 100)
    val s = late(migrate(HouseholdListState(), "Den", eggs), eggs, todo("Milk", created = shipped + 200),
        todo("eggs", created = shipped + 300))
    assertEquals(setOf("Eggs", "Milk"), s.live().map { it.text.value }.toSet())
  }

  @Test fun onePortalWithSeveralItemsUsesPlural() {
    val s = migrate(HouseholdListState(), "Den", todo("Eggs"), todo("Milk"))
    assertTrue(HouseholdListMigration.summary(s)!!.body.startsWith("Den had 2 items."))
  }

  @Test fun twoPortalsWithoutOverlapHaveNoDuplicateLine() {
    val s = migrate(migrate(HouseholdListState(), "Den", todo("Eggs")), "Attic", todo("Milk"), todo("Jam"))
    val summary = HouseholdListMigration.summary(s)!!
    assertEquals("Your two To-do lists are now one", summary.title)
    assertEquals("Attic had 2 items and Den had 1. They’re all on the household list now. " +
        "It syncs with Portal Toolkit on your phones too.", summary.body)
  }

  @Test fun threePortalsListSeveralDuplicates() {
    var s = migrate(HouseholdListState(), "Den", todo("Eggs"), todo("Milk"))
    s = migrate(s, "Attic", todo("Eggs"), todo("Milk"))
    s = migrate(s, "Kitchen", todo("Jam"))
    val summary = HouseholdListMigration.summary(s)!!
    assertEquals("Your To-do lists are now one", summary.title)
    assertEquals("Attic had 2 items, Den had 2 and Kitchen had 1. They’re all on the household list now. " +
        "Eggs, Milk were on both, so they’re there once. It syncs with Portal Toolkit on your phones too.", summary.body)
  }

  @Test fun removedMigratedItemsDoNotCount() {
    val s = migrate(HouseholdListState(), "Den", todo("Eggs"))
    val gone = HouseholdListOps.remove(s, s.live().single().id, "Den", now + 1).state
    assertEquals(null, HouseholdListMigration.summary(gone))
  }
}
