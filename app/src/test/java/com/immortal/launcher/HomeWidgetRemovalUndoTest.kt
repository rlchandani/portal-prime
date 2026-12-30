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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Undo after Remove, with the real store: the same widget in the same place, or nothing at all. */
class HomeWidgetRemovalUndoTest {
  private val context = PrefsPortal().context

  private fun w(id: String, page: Int, column: Int = 0, kind: String = HomeWidgetStore.KIND_WEATHER) =
      HomeWidget(kind = kind, customId = id, spanX = 1, spanY = 4, explicitSize = true, slot = Slot(page, column, 0))

  private val a = w("a", 0)
  private val b = w("b", 1, column = 2)
  private val c = w("c", 2, kind = HomeWidgetStore.KIND_NEWS)
  private val app = HomeWidget(appWidgetId = 7, providerPackage = "kit.app", providerClass = "kit.app.Card", slot = Slot(0, 2, 0))

  private fun saved() = HomeWidgetStore.load(context)

  /** As the Remove button does it. */
  private fun remove(widget: HomeWidget): HomeWidgetCarry.Undo? {
    val before = saved()
    assertTrue(HomeWidgetStore.replaceIfUnchanged(context, before, HomeWidgetStore.without(before, widget.key)))
    return HomeWidgetCarry.Undo.ofRemoval(before, widget)
  }

  private fun undo(undo: HomeWidgetCarry.Undo) = HomeWidgetStore.replaceIfUnchanged(context, undo.after, undo.before)

  /** As leaving Customize does it. */
  private fun done(undo: HomeWidgetCarry.Undo, kept: Set<Int> = emptySet()): HomeWidgetCarry.Undo {
    val now = saved()
    val closed = HomeSlots.closeEmptyPages(now, kept)
    if (closed != null) assertTrue(HomeWidgetStore.replaceIfUnchanged(context, now, closed.widgets))
    return undo.afterClosing(now, closed, kept)
  }

  @Test fun itComesBackWithItsSizePlaceAndIdentity() {
    HomeWidgetStore.save(context, listOf(a, b, c))
    val undo = remove(b)!!
    assertEquals("the bar stays while this is the saved layout", saved(), undo.after)
    assertEquals("Weather removed", undo.text)
    assertEquals(listOf(a, c), saved())
    assertTrue(undo(undo))
    assertEquals(listOf(a, b, c), saved())
    assertEquals(1, undo.returnsTo)
  }

  @Test fun theOnlyWidgetOfTheLastPageBringsItsPageBack() {
    HomeWidgetStore.save(context, listOf(a, b))
    val undo = remove(b)!!
    assertEquals(1, HomePresentation.page(saved(), 0).count)
    assertTrue(undo(undo))
    assertEquals(2, HomePresentation.page(saved(), 0).count)
    assertEquals("and Home goes there", 1, undo.returnsTo)
  }

  @Test fun anAutoArrangedHomeIsArrangedAsBefore() {
    val all = (0..5).map { HomeWidget(kind = HomeWidgetStore.KIND_WEATHER, customId = "auto$it") }
    HomeWidgetStore.save(context, all)
    assertTrue(undo(remove(all[1])!!))
    assertEquals(all, saved())
  }

  @Test fun anotherAppsWidgetHasNoUndo() {
    HomeWidgetStore.save(context, listOf(a, app))
    assertNull(remove(app))
    assertEquals(listOf(a), saved())
    // It isn't lost for the others beside it.
    HomeWidgetStore.save(context, listOf(a, app))
    assertTrue(undo(remove(a)!!))
    assertEquals(listOf(a, app), saved())
  }

  @Test fun aWidgetThatWasAlreadyGoneHasNoUndo() = assertNull(HomeWidgetCarry.Undo.ofRemoval(listOf(a), b))

  @Test fun afterASecondRemovalOnlyThatOneComesBack() {
    HomeWidgetStore.save(context, listOf(a, b, c))
    val first = remove(b)!!
    val second = remove(c)!!
    assertFalse("too late for the first", undo(first))
    assertEquals(listOf(a), saved())
    assertTrue(undo(second))
    assertEquals(listOf(a, c), saved())
  }

  @Test fun aLayoutFromElsewhereMeanwhileStays() {
    HomeWidgetStore.save(context, listOf(a, b))
    val undo = remove(b)!!
    val theirs = listOf(a.copy(slot = Slot(0, 3, 0)), c)
    HomeWidgetStore.save(context, theirs)
    assertFalse(undo(undo))
    assertEquals(theirs, saved())
    assertEquals("nor does Done make it fit", undo, undo.afterClosing(theirs, null, emptySet()))
  }

  // --- Done during the eight seconds ---

  @Test fun afterDoneTheClosedPageComesBackWithIt() {
    HomeWidgetStore.save(context, listOf(a, b, c))
    val undo = done(remove(b)!!)
    assertEquals(listOf(a, c.copy(slot = Slot(1, 0, 0))), saved())
    assertTrue(undo(undo))
    assertEquals(listOf(a, b, c), saved())
  }

  @Test fun afterDoneAPageEmptiedEarlierDoesNotComeBackEmpty() {
    val d = w("d", 3)
    HomeWidgetStore.save(context, listOf(a, b, c, d))
    remove(b)
    val undo = done(remove(c)!!)
    assertTrue(undo(undo))
    assertEquals(listOf(a, c.copy(slot = Slot(1, 0, 0)), d.copy(slot = Slot(2, 0, 0))), saved())
    assertEquals(1, undo.returnsTo)
  }

  @Test fun theSameWhenDoneHadNothingToClose() {
    HomeWidgetStore.save(context, listOf(a, b, c))
    remove(b)
    // Page 3 was the last one: it is gone without closing anything.
    val undo = done(remove(c)!!)
    assertEquals(listOf(a), saved())
    assertTrue(undo(undo))
    assertEquals(listOf(a, c.copy(slot = Slot(1, 0, 0))), saved())
  }

  @Test fun aGapTheHouseholdMeantStays() {
    HomeWidgetStore.save(context, listOf(a, c))
    val undo = done(remove(c)!!, kept = setOf(1))
    assertTrue(undo(undo))
    assertEquals(listOf(a, c), saved())
  }
}
