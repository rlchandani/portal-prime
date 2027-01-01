/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.mutableStateOf
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page "Used before": what it offers, and adding what was chosen in one go. */
class HouseholdListBeforeTest {
  private val now = 1_800_000_000_000L
  private val c = HouseholdListCommands("Kitchen") { true }

  private fun listWith(vararg texts: String): HouseholdListState =
      texts.foldIndexed(HouseholdListState()) { i, s, t -> c.add(s, t, now - 100_000 + i).state }

  private fun HouseholdListState.idOf(text: String): String = liveByText(text)!!.id
  private fun HouseholdListState.ticked(text: String, at: Long) = HouseholdListOps.setDone(this, idOf(text), true, "Kitchen", at).state
  private fun HouseholdListState.removed(text: String, at: Long) = HouseholdListOps.remove(this, idOf(text), "Kitchen", at).state
  private fun HouseholdListState.openTexts(): List<String> = open().map { it.text.value }
  private fun offered(s: HouseholdListState): List<String> = HouseholdListBefore.entries(s).map { it.name }

  @Test fun offersTickedAndRemovedOnesLatestFirstWithoutWhatIsOpen() {
    val s = listWith("Milk", "Eggs", "Rice", "Tea").ticked("Milk", now - 30).removed("Eggs", now - 10).ticked("Rice", now - 20)
    assertEquals(listOf("Eggs", "Rice", "Milk"), offered(s))
  }

  @Test fun offersFiftyAtMostAndTheLatestOfThem() {
    val names = Array(60) { "Thing $it" }
    val s = names.foldIndexed(listWith(*names)) { i, list, name -> list.ticked(name, now - 1_000 + i) }
    assertEquals((59 downTo 10).map { "Thing $it" }, offered(s))
  }

  @Test fun tenAtOnceAndOneUndo() {
    val names = List(10) { "Thing $it" }
    val start = names.foldIndexed(listWith("Tea", *names.toTypedArray())) { i, s, name ->
      if (i % 2 == 0) s.ticked(name, now - 100 + i) else s.removed(name, now - 100 + i)
    }
    val r = c.addPicked(start, offered(start), now)
    assertEquals((names + "Tea").toSet(), r.state.openTexts().toSet())
    assertEquals("Added 5 items, moved 5 back to the list.", r.feedback.text)
    assertNotNull("the page may close", r.focusId)
    val undone = c.undo(r.state, r.feedback.undo!!, now + 1).state
    assertEquals(listOf("Tea"), undone.openTexts())
    assertEquals("ticked again, not gone", 5, undone.done().size)
  }

  @Test fun aNameWithACommaStaysOneThing() {
    val start = listWith("salt, coarse", "Milk").removed("salt, coarse", now - 20).removed("Milk", now - 10)
    assertEquals(setOf("salt, coarse", "Milk"), c.addPicked(start, offered(start), now).state.openTexts().toSet())
  }

  @Test fun oneIsAddedWithItsName() {
    val start = listWith("Milk").removed("Milk", now - 10)
    val r = c.addPicked(start, listOf("Milk"), now)
    assertEquals("Added Milk.", r.feedback.text)
    assertEquals(listOf("Milk"), r.state.openTexts())
  }

  @Test fun whatSomeoneElseAddedMeanwhileIsNotAddedTwice() {
    val start = listWith("Milk", "Eggs").removed("Milk", now - 20).removed("Eggs", now - 10)
    val meanwhile = HouseholdListOps.add(start, "milk", "Hall", now - 5).state
    val r = c.addPicked(meanwhile, listOf("Eggs", "Milk"), now)
    assertEquals(1, r.state.open().count { HouseholdListText.norm(it.text.value) == "milk" })
    assertEquals("Added 1 item, 1 was already there.", r.feedback.text)
    assertEquals("Undo leaves theirs", listOf("milk"), c.undo(r.state, r.feedback.undo!!, now + 1).state.openTexts())
  }

  @Test fun undoSkipsOnlyWhatWasChangedMeanwhile() {
    val start = listWith("Milk", "Eggs", "Bread").ticked("Milk", now - 30).removed("Eggs", now - 20).removed("Bread", now - 10)
    val r = c.addPicked(start, offered(start), now)
    val renamed = HouseholdListOps.rename(r.state, r.state.idOf("Eggs"), "Six eggs", "Hall", now + 5).state
    val one = c.undo(renamed, r.feedback.undo!!, now + 10)
    assertEquals(listOf("Six eggs"), one.state.openTexts())
    assertEquals("Undone, except for 1 changed meanwhile.", one.feedback.text)
    val all = listOf("Milk", "Eggs", "Bread").fold(r.state) { s, name -> s.ticked(name, now + 5) }
    val none = c.undo(all, r.feedback.undo!!, now + 10)
    assertSame(all, none.state)
    assertEquals("They were changed meanwhile, so they stay as they are.", none.feedback.text)
  }

  @Test fun aFullListAddsNothingAndNamesWhatDoesNotFit() {
    val full = listWith(*Array(HouseholdListOps.MAX_ITEMS) { "Thing $it" }).ticked("Thing 1", now - 10)
    val r = c.addPicked(full, listOf("Thing 1", "Plantains"), now)
    assertSame(full, r.state)
    assertEquals("The list is full: no room for Plantains. Nothing was added.", r.feedback.text)
    assertNull("the page and the choice stay", r.focusId)
    assertNull(r.feedback.undo)
    val one = c.addPicked(full, listOf("Plantains"), now).feedback
    assertEquals(r.feedback.text, one.text)
    assertTrue("clearing Thing 1 makes its room", one.clearDone)
    assertFalse("not for both", r.feedback.clearDone)
    assertEquals("The list is full: no room for Tea and Rice. Nothing was added.",
        c.addPicked(full, listOf("Tea", "Rice"), now).feedback.text)
    assertEquals("The list is full: no room for Tea, Rice and 2 more. Nothing was added.",
        c.addPicked(full, listOf("Tea", "Rice", "Oats", "Figs"), now).feedback.text)
  }

  @Test fun theButtonCounts() {
    assertEquals(listOf("Add", "Add 1 item", "Add 7 items"), listOf(0, 1, 7).map { HouseholdListBefore.label(it) })
  }

  @Test fun offUntilSomebodyTurnsItOn() {
    val context = PrefsPortal().context
    assertFalse(HouseholdListBeforeConfig.load(context).enabled)
    HouseholdListBeforeConfig.setEnabled(context, true)
    assertTrue(HouseholdListBeforeConfig.load(context).enabled)
  }

  @Test fun theListMovesToWhatWasJustAdded() {
    val start = listWith("Milk", "Eggs", "Bread", "Bananas").ticked("Eggs", now - 20).ticked("Bananas", now - 10)
    val before = HouseholdListBefore(mutableStateOf(true), mutableStateOf(""))
    HouseholdListBefore.entries(start).forEach { before.toggle(it.key) }
    val list = c.addPicked(start, before.chosen(HouseholdListBefore.entries(start)), now).state
    before.closeAdded()
    assertFalse(before.open)
    assertTrue("nothing stays chosen", before.keys.isEmpty())
    assertNull("not on the list yet", HouseholdListBefore.firstAdded(start, before.added))
    val first = HouseholdListBefore.firstAdded(list, before.added)!!
    assertTrue(list.openTexts()[first] in setOf("Eggs", "Bananas"))
    assertTrue("none of them stands above", list.openTexts().take(first).none { it in setOf("Eggs", "Bananas") })
    before.shownAdded()
    assertNull("only once", HouseholdListBefore.firstAdded(list, before.added))
  }

  /** Eggs and bananas are chosen on the page; [added] then puts them on the list, as "Add" does. */
  private inner class Chosen {
    private val start = listWith("Milk", "Eggs", "Bread", "Bananas").ticked("Eggs", now - 20).ticked("Bananas", now - 10)
    val before = HouseholdListBefore(mutableStateOf(true), mutableStateOf(""))
    val list = mutableStateOf(start)
    val scroll = ScrollState(0)

    fun added() {
      HouseholdListBefore.entries(start).forEach { before.toggle(it.key) }
      list.value = c.addPicked(start, before.chosen(HouseholdListBefore.entries(start)), now).state
      before.closeAdded()
    }

    fun sheet(test: suspend (suspend () -> Unit) -> Unit) =
        HomeComposition().run({ ShowAddedItems(before, list.value, scroll) { 40 + 100 * it } }) { settle -> settle(); test(settle) }
  }

  @Test fun theSheetScrollsToWhatWasAddedOnce() = Chosen().run {
    sheet { settle ->
      assertEquals(0, scroll.value)
      added()
      val first = HouseholdListBefore.firstAdded(list.value, before.added)!!
      settle()
      assertEquals(40 + 100 * first, scroll.value)
      assertTrue(before.added.isEmpty())
      scroll.scrollTo(0)
      list.value = c.add(list.value, "Tea", now + 1).state
      settle()
      assertEquals("a later change moves nothing", 0, scroll.value)
    }
  }

  @Test fun aFingerOnTheListWinsAndNothingJumpsAfterTheNextSync() = Chosen().run {
    sheet { settle ->
      coroutineScope {
        val finger = launch(start = CoroutineStart.UNDISPATCHED) {
          scroll.scroll(MutatePriority.UserInput) { scrollBy(7f); awaitCancellation() }
        }
        added()
        settle()
        assertEquals("where the finger has it", 7, scroll.value)
        assertTrue("offered all the same", before.added.isEmpty())
        finger.cancelAndJoin()
      }
      list.value = c.add(list.value, "Tea", now + 1).state
      settle()
      assertEquals(7, scroll.value)
    }
  }

  @Test fun theMessageGetsRoomUnderTheListOnlyWithThePageOn() {
    assertEquals(112, HouseholdListBefore.messageRoomPx(pageOn = true, messagePx = 100, gapPx = 12))
    assertNull("no message", HouseholdListBefore.messageRoomPx(pageOn = true, messagePx = 0, gapPx = 12))
    assertNull("switched off", HouseholdListBefore.messageRoomPx(pageOn = false, messagePx = 100, gapPx = 12))
  }

  /** What they do is above; here, that the sheet uses them. */
  @Test fun theSmallSheetScrollsToWhatWasAddedAndMakesRoomForTheMessage() {
    val path = "src/main/java/com/immortal/launcher/HouseholdListActivity.kt"
    val sheet = listOf(File(path), File("app/$path")).first { it.isFile }.readText()
    val body = sheet.substringAfter("private fun ColumnScope.CompactSheetBody(").substringBefore("\n}\n")
    assertTrue("ShowAddedItems(before, view.list, scroll, rowTop)" in body)
    assertEquals("both ways the list stands", 2, Regex("scroll = scroll\\)").findAll(body).count())
    val under = sheet.substringAfter("else CompactSheetBody(").substringBefore("} else {")
    assertTrue("HouseholdListBefore.messageRoomPx(onAllBefore != null, messagePx," in under)
    assertTrue("Spacer(Modifier.height(with(LocalDensity.current) { it.toDp() }))" in under)
    assertTrue("onSizeChanged { messagePx = it.height }" in sheet)
  }

  @Test fun backAddsNothingToMoveTo() {
    val before = HouseholdListBefore(mutableStateOf(true), mutableStateOf("eggs"))
    before.close()
    assertTrue(before.added.isEmpty())
  }
}
