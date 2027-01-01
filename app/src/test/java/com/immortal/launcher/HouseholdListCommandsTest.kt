/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.HouseholdListCommands.Undo
import org.junit.Assert.*
import org.junit.Test

class HouseholdListCommandsTest {
  private val fa = "Family Area"
  private val now = 1_800_000_000_000L
  private val c = HouseholdListCommands(by = fa, online = { true })
  private val eggs = HouseholdListText.idFor("Eggs")
  private val start = HouseholdListOps.add(HouseholdListState(), "Eggs", fa, now - 1_000).state

  @Test fun add_feedbackAndUndo() {
    val r = c.add(start, "Milk", now)
    assertEquals("Added Milk.", r.feedback.text)
    val wrote = Stamp(now, fa)
    assertEquals(Undo.Remove(HouseholdListText.idFor("Milk"), wrote, wrote), r.feedback.undo)
    assertEquals("Eggs is already on the list.", c.add(start, "eggs", now).feedback.text)
    assertEquals("Type something to add first.", c.add(start, "  ", now).feedback.text)
    val offline = HouseholdListCommands(fa, online = { false }).add(start, "Milk", now)
    assertEquals("Added Milk. Saved on this Portal. It syncs when the network is back.", offline.feedback.text)
  }

  @Test fun tickRemoveAndUndo_roundTrip() {
    val ticked = c.toggle(start, eggs, now)
    assertEquals("Ticked Eggs.", ticked.feedback.text)
    val undone = c.undo(ticked.state, ticked.feedback.undo!!, now + 10)
    assertFalse(undone.state.items.getValue(eggs).done.value)
    assertEquals("Undone.", undone.feedback.text)
    assertEquals("Put Eggs back on the list.", c.toggle(ticked.state, eggs, now + 20).feedback.text)
    val removed = c.remove(start, eggs, now)
    assertEquals("Removed Eggs.", removed.feedback.text)
    assertTrue(c.undo(removed.state, removed.feedback.undo!!, now + 5).state.items.getValue(eggs).alive)
  }

  @Test fun undoOfAnAdd_leavesWhatAnotherPortalChanged() {
    val added = c.add(start, "Milk", now)
    val milk = added.focusId!!
    val renamed = HouseholdListOps.rename(added.state, milk, "Oat milk", "Kitchen", now + 5).state
    val ticked = HouseholdListOps.setDone(added.state, milk, true, "Kitchen", now + 5).state
    for (changed in listOf(renamed, ticked)) {
      val r = c.undo(changed, added.feedback.undo!!, now + 10)
      assertSame(changed, r.state)
      assertEquals("It was changed meanwhile, so it stays as it is.", r.feedback.text)
    }
    val moved = HouseholdListOps.move(added.state, milk, 9.0, "Kitchen", now + 5).state
    assertFalse("only its place changed", c.undo(moved, added.feedback.undo!!, now + 10).state.items.getValue(milk).alive)
    val gone = HouseholdListOps.remove(added.state, milk, "Kitchen", now + 5).state
    assertEquals("Undone.", c.undo(gone, added.feedback.undo!!, now + 10).feedback.text)
  }

  @Test fun undoOfATick_looksOnlyAtTheTick() {
    val ticked = c.toggle(start, eggs, now)
    val renamed = HouseholdListOps.rename(ticked.state, eggs, "Six eggs", "Kitchen", now + 5).state
    val undone = c.undo(renamed, ticked.feedback.undo!!, now + 10).state.items.getValue(eggs)
    assertFalse(undone.done.value)
    assertEquals("Six eggs", undone.text.value)
    val again = HouseholdListOps.setDone(ticked.state, eggs, true, "Kitchen", now + 5).state
    assertSame("ticked there too", again, c.undo(again, ticked.feedback.undo!!, now + 10).state)
  }

  @Test fun undoOfARename_leavesANewerName() {
    val renamed = c.rename(start, eggs, "Six eggs", now)
    val undo = renamed.feedback.undo!!
    val again = HouseholdListOps.rename(renamed.state, eggs, "Brown eggs", "Kitchen", now + 5).state
    val r = c.undo(again, undo, now + 10)
    assertSame(again, r.state)
    assertEquals("It was changed meanwhile, so it stays as it is.", r.feedback.text)
    val ticked = HouseholdListOps.setDone(renamed.state, eggs, true, "Kitchen", now + 5).state
    val undone = c.undo(ticked, undo, now + 10)
    assertEquals("a tick is not a new name", "Eggs", undone.state.items.getValue(eggs).text.value)
    assertTrue(undone.state.items.getValue(eggs).done.value)
    assertEquals("Undone.", undone.feedback.text)
  }

  @Test fun clearDone_countsAndUndoes() {
    var s = HouseholdListOps.add(start, "Rice", fa, now - 900).state
    s = c.toggle(s, eggs, now - 800).state
    s = c.toggle(s, HouseholdListText.idFor("Rice"), now - 700).state
    val cleared = c.clearDone(s, now)
    assertEquals("Cleared 2 done items.", cleared.feedback.text)
    assertTrue(cleared.state.done().isEmpty())
    assertEquals(2, c.undo(cleared.state, cleared.feedback.undo!!, now + 1).state.done().size)
  }

  /** [HouseholdListOps.MAX_ITEMS] things, the first [done] of them ticked. */
  private fun fullList(done: Int) = HouseholdListState((1..HouseholdListOps.MAX_ITEMS).map {
    HouseholdListOps.add(HouseholdListState(), "Thing $it", fa, now - 5_000, done = it <= done).state.items.values.single()
  }.associateBy { it.id })

  @Test fun aFullListSaysSoOffersClearDoneAndLosesNothing() {
    val s = fullList(done = 2)
    val r = c.add(s, "Tea", now)
    assertEquals("The list is full. “Clear done” makes room.", r.feedback.text)
    assertTrue(r.feedback.clearDone)
    assertSame("nothing goes by itself", s, r.state)
    assertNull(r.focusId)
    assertTrue("too long is another matter", c.add(s, "x".repeat(61), now).feedback.text.startsWith("That’s too long"))
    assertTrue(c.addPicked(s, listOf("Tea"), now).feedback.clearDone)
    assertTrue(c.addPicked(s, listOf("Tea", "Rice"), now).feedback.clearDone)
    assertEquals("Added Tea.", c.add(c.clearDone(s, now).state, "Tea", now + 1).feedback.text)
  }

  @Test fun clearDoneIsOfferedOnlyWhereItHelps() {
    val open = c.add(fullList(done = 0), "Tea", now).feedback
    assertEquals("The list is full. Remove something to make room.", open.text)
    assertFalse(open.clearDone)
    var s = HouseholdListOps.clearDone(fullList(done = 600), fullList(done = 600).items.keys.toList(), fa, now).state
    for (i in 1..300) s = HouseholdListOps.add(s, "New $i", fa, now).state
    val r = c.add(c.toggle(s, HouseholdListText.idFor("New 1"), now).state, "Tea", now)
    assertEquals("The list is full. What was removed still takes up room for up to 30 days.", r.feedback.text)
    assertFalse(r.feedback.clearDone)
  }

  @Test fun clearDoneIsNotOfferedWhenWhatWasRemovedFillsTheRest() {
    val removed = (1..HouseholdListOps.MAX_ENTRIES - HouseholdListOps.MAX_ITEMS).map {
      val one = HouseholdListOps.add(HouseholdListState(), "Gone $it", fa, now - 5_000).state
      HouseholdListOps.remove(one, one.items.keys.single(), fa, now - 4_000).state.items.values.single()
    }.associateBy { it.id }
    val s = HouseholdListState(fullList(done = 2).items + removed)
    val wait = "What was removed still takes up room for up to 30 days."
    val r = c.add(s, "Tea", now)
    assertEquals("The list is full. $wait", r.feedback.text)
    assertFalse(r.feedback.clearDone)
    assertEquals("and it is so", "The list is full. $wait", c.add(c.clearDone(s, now).state, "Tea", now + 1).feedback.text)
    for (names in listOf(listOf("Tea"), listOf("Tea", "Rice"))) {
      val picked = c.addPicked(s, names, now).feedback
      assertTrue(picked.text, picked.text.endsWith("Nothing was added. $wait"))
      assertFalse(picked.clearDone)
    }
    assertEquals("The list is full. “Clear completed” makes room.",
        todoAddError(HouseholdListOps.Outcome.Full, fullList(done = 2), "Tea"))
    assertEquals("The list is full. $wait", todoAddError(HouseholdListOps.Outcome.Full, s, "Tea"))
  }

  @Test fun severalThatDoNotFitAreOfferedClearDoneOnlyIfThenTheyAllDo() {
    val almost = HouseholdListState(fullList(done = 2).items - HouseholdListText.idFor("Thing 600"))
    val two = c.addPicked(almost, listOf("Tea", "Rice"), now).feedback
    assertTrue(two.text, two.text.startsWith("The list is full"))
    assertTrue(two.clearDone)
    assertEquals("Added 2 items.", c.addPicked(c.clearDone(almost, now).state, listOf("Tea", "Rice"), now + 1).feedback.text)
    assertFalse("four need more than that", c.addPicked(almost, listOf("Tea", "Rice", "Oats", "Figs"), now).feedback.clearDone)
  }

  @Test fun aRefusedItemStaysInTheTextField() {
    fun field(s: HouseholdListState, typed: String) = draftAfter(typed, c.add(s, typed, now).focusId)
    assertEquals("Tea", field(fullList(done = 2), "Tea"))
    assertEquals("", field(start, "Tea"))
    assertEquals("already there", "", field(start, "Eggs"))
    val pane = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.exists() }
        .resolve("com/immortal/launcher/HouseholdListAddPane.kt").readText()
    assertTrue("draft = draftAfter(draft, id)" in pane)
  }

  @Test fun theMessageOfTheSheetHasTheButton() {
    val sheet = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.exists() }
        .resolve("com/immortal/launcher/HouseholdListActivity.kt").readText()
    assertTrue("if (current?.first?.clearDone == true)" in sheet)
    assertTrue("it asks first", "onClearDone = { toast.clear(); place.open(ListDialog.ClearDone) }" in sheet)
  }

  @Test fun renameAndConflictChoices() {
    assertEquals("A name can’t be empty. Use Remove to take it off the list.", c.rename(start, eggs, " ", now).feedback.text)
    val r = c.rename(start, eggs, "Free-range eggs", now)
    assertEquals("Renamed to Free-range eggs.", r.feedback.text)
    assertEquals(Undo.Rename(eggs, "Eggs", Stamp(now, fa)), r.feedback.undo)
    assertEquals("Kept “Eggs”.", c.keepName(start, eggs, now).feedback.text)
  }

  @Test fun moveToTop_onlyWhenNotAlreadyFirst() {
    val s = HouseholdListOps.add(start, "Bread", fa, now - 500).state
    assertEquals("Moved to the top.", c.moveToTop(s, eggs, now).feedback.text)
    assertNull(c.moveToTop(s, HouseholdListText.idFor("Bread"), now).feedback.text.takeIf { it.isNotEmpty() })
  }

  @Test fun reorder_placesBetweenNeighbours() {
    var s = start
    listOf("A", "B", "C").forEach { s = HouseholdListOps.add(s, it, fa, now).state } // open: C, B, A, Eggs
    val moved = c.moveBefore(s, eggs, beforeId = HouseholdListText.idFor("B"), now = now + 1).state
    assertEquals(listOf("C", "Eggs", "B", "A"), moved.open().map { it.text.value })
    val toEnd = c.moveBefore(s, HouseholdListText.idFor("C"), beforeId = null, now = now + 2).state
    assertEquals(listOf("B", "A", "Eggs", "C"), toEnd.open().map { it.text.value })
  }
}
