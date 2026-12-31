/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Turning the small Portal builds the household list and the Store anew: what was typed or opened must still be there. */
class TurnedPagesTest {
  /** One page, built anew by [turned] with what Android saved, and by [openedAnew] without it. */
  private class Page<T : Any>(private val content: @Composable () -> T) {
    private var saved: Map<String, List<Any?>>? = null

    /** Only what fits in Android's Bundle: text, yes or no, or nothing. Anything else fails the test when it is composed. */
    private fun fits(value: Any): Boolean = when (value) {
      is String, is Boolean -> true
      is MutableState<*> -> value.value.let { it == null || it is String || it is Boolean }
      else -> false
    }

    fun openedAnew(use: (T) -> Unit) { saved = null; turned(use) }

    fun turned(use: (T) -> Unit) {
      val registry = SaveableStateRegistry(saved, ::fits)
      lateinit var shown: T
      HomeComposition().run({
        CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { shown = content() }
      }) { settle ->
        settle()
        use(shown)
        settle()
        saved = registry.performSave()
      }
    }
  }

  private fun app(name: String): CatalogApp = CatalogApp(name = name, packageName = "org.example.${name.lowercase()}",
      source = "fdroid", fdroidId = null, apkUrl = null, versionCode = 1L, description = "", category = "Tools")

  private val clock = app("Clock")
  private val radio = app("Radio")
  private val catalog = listOf(clock, radio)

  @Test fun aHalfTypedEntryIsStillThereAndAnAddedOneIsNot() {
    val list = Page { rememberHouseholdDraft() }
    list.openedAnew { it.value = "mil" }
    list.turned {
      assertEquals("mil", it.value)
      it.value = "" // Add
    }
    list.turned {
      assertEquals("", it.value)
      it.value = "egg"
    }
    list.openedAnew { assertEquals("a new page starts empty", "", it.value) }
  }

  @Test fun theOpenItemAndItsNewNameAreStillThere() {
    val list = Page { rememberHouseholdListPlace(startInSettings = false) }
    list.openedAnew {
      assertNull(it.dialog)
      it.open(ListDialog.Item("h1"))
      it.startRenaming("Milk")
      it.type("Oat milk")
    }
    list.turned {
      assertEquals(ListDialog.Item("h1"), it.dialog)
      assertEquals("Oat milk", it.newName)
      assertEquals("\"Done\" still knows it is a new name", "Oat milk", renameOnDone(it.nameBefore, it.newName))
      it.stopRenaming()
    }
    list.turned {
      assertEquals("the item stays open", ListDialog.Item("h1"), it.dialog)
      assertNull(it.newName)
      it.startRenaming("Milk")
      it.close()
    }
    list.turned {
      assertNull("closed stays closed", it.dialog)
      assertNull(it.newName)
      it.open(ListDialog.Item("h1"))
    }
    list.openedAnew { assertNull("a new page starts on the list", it.dialog) }
  }

  @Test fun aNewNameNeverLandsOnAnotherItem() {
    val list = Page { rememberHouseholdListPlace(startInSettings = false) }
    list.openedAnew {
      it.open(ListDialog.Item("h1"))
      it.startRenaming("Milk")
      it.open(ListDialog.Item("h2"))
      assertEquals(ListDialog.Item("h2"), it.dialog)
      assertNull(it.newName)
    }
  }

  @Test fun theCursorIsAtTheEndWhenTheFieldIsBuilt() {
    var name = "Oat milk"
    val page = Page { rememberNewNameField(name) }
    page.openedAnew { assertEquals(TextRange(8), it.value.selection) }
    name = "Oaty milk"
    page.turned { assertEquals("built anew: at the end", TextRange(9), it.value.selection) }
  }

  @Test fun typingInTheMiddleKeepsTheCursorThere() {
    val typed = mutableStateOf("Oat milk")
    lateinit var field: MutableState<TextFieldValue>
    HomeComposition().run({ field = rememberNewNameField(typed.value) }) { settle ->
      settle()
      field.value = newNameTyped(TextFieldValue("Oaty milk", TextRange(4)))
      typed.value = field.value.text
      settle()
      assertEquals("Oaty milk", field.value.text)
      assertEquals(TextRange(4), field.value.selection)
    }
  }

  @Test fun aNameThatIsTooLongIsCut() {
    val cut = newNameTyped(TextFieldValue("a".repeat(70), TextRange(70)))
    assertEquals(HouseholdListText.MAX_TEXT, cut.text.length)
    assertEquals(TextRange(HouseholdListText.MAX_TEXT), cut.selection)
  }

  @Test fun anItemWindowWaitsForTheListButARemovedItemSaysSo() {
    val id = HouseholdListText.idFor("Milk")
    val full = HouseholdListOps.add(HouseholdListState(), "Milk", "Kitchen", 1_000L).state
    val removed = HouseholdListOps.remove(full, id, "Kitchen", 2_000L).state
    Page { rememberHouseholdListPlace(startInSettings = false) }.openedAnew {
      it.open(ListDialog.Item(id))
      assertNull("not read yet", it.dialogOver(HouseholdListState()))
      assertEquals(ListDialog.Item(id), it.dialogOver(full))
      assertTrue("nothing is left on the list", removed.live().isEmpty())
      assertEquals("the window stays and says so", ListDialog.Item(id), it.dialogOver(removed))
      it.open(ListDialog.ClearDone)
      assertEquals("only item windows wait", ListDialog.ClearDone, it.dialogOver(HouseholdListState()))
    }
  }

  @Test fun theListSettingsStayOpenOrClosed() {
    val list = Page { rememberHouseholdListPlace(startInSettings = false) }
    list.openedAnew { it.settings = true }
    list.turned { assertTrue(it.settings) }
    val fromCard = Page { rememberHouseholdListPlace(startInSettings = true) }
    fromCard.openedAnew {
      assertTrue(it.settings)
      it.settings = false
    }
    fromCard.turned { assertFalse("back on the list, although it was opened in the settings", it.settings) }
  }

  @Test fun whatWasChosenFromUsedBeforeIsStillChosen() {
    fun entry(name: String) = HouseholdListBefore.Entry(name, HouseholdListText.norm(name))
    val entries = listOf(entry("Milk"), entry("salt, coarse"), entry("Eggs"))
    val page = Page { rememberHouseholdListBefore() }
    page.openedAnew {
      assertFalse(it.open)
      it.show()
      assertEquals(emptyList<String>(), it.chosen(entries))
      it.toggle("eggs")
      it.toggle("milk")
      it.toggle("salt, coarse")
      it.toggle("milk")
    }
    page.turned {
      assertTrue(it.open)
      assertEquals("in the page's order", listOf("salt, coarse", "Eggs"), it.chosen(entries))
      assertEquals("on the list meanwhile", listOf("Eggs"), it.chosen(listOf(entry("Eggs"))))
      it.close()
    }
    page.turned {
      assertFalse(it.open)
      it.show()
      assertEquals("chosen anew each time", emptyList<String>(), it.chosen(entries))
    }
    page.openedAnew { assertFalse("a new sheet starts on the list", it.open) }
  }

  /** "Clear done" is asked again; the one-time migration window is marked as seen when it opens. */
  @Test fun aQuestionClosesWhenTurned() {
    val list = Page { rememberHouseholdListPlace(startInSettings = false) }
    list.openedAnew {
      it.open(ListDialog.Item("h1"))
      it.open(ListDialog.ClearDone)
      assertEquals(ListDialog.ClearDone, it.dialog)
    }
    list.turned { assertNull(it.dialog) }
  }

  @Test fun theStoreKeepsItsSearchAndTheOpenedApp() {
    val store = Page { rememberStorePlace() }
    store.openedAnew {
      it.search("rad")
      assertNull(it.opened(catalog))
      it.open(radio)
    }
    store.turned {
      assertEquals("rad", it.query)
      assertNull("the list until the catalog is there", it.opened(emptyList()))
      assertEquals(radio, it.opened(catalog))
      it.open(null)
    }
    store.turned {
      assertNull("closed stays closed", it.opened(catalog))
      assertEquals("rad", it.query)
      it.open(clock)
    }
    store.openedAnew {
      assertEquals("", it.query)
      assertNull(it.opened(catalog))
    }
  }

  @Test fun anAppThatLeftTheCatalogGivesTheList() {
    val store = Page { rememberStorePlace() }
    store.openedAnew { it.open(radio) }
    store.turned { assertNull(it.opened(listOf(clock))) }
  }

  @Test fun typingWhileTheAppIsLookedUpStaysOnTheList() {
    val store = Page { rememberStorePlace() }
    store.openedAnew { it.open(radio) }
    store.turned {
      it.search("clo")
      assertNull(it.opened(catalog))
    }
  }

  /** The pages can't be drawn here; this pins that they use what is kept, once for all layouts. */
  @Test fun bothPagesUseIt() {
    val sheet = source("HouseholdListActivity.kt")
    assertEquals("in the sheet, not in a layout", 1, sheet.split("rememberHouseholdDraft()").size - 1)
    assertTrue("rememberHouseholdDraft()" in sheet.substringAfter("fun HouseholdListSheet(").substringBefore("\n}\n"))
    assertTrue("val place = rememberHouseholdListPlace(startInSettings)" in sheet.substringAfter("fun HouseholdListSheet(").substringBefore("\n}\n"))
    assertTrue("place.dialogOver(view.list)?.let" in sheet)
    assertTrue("val before = rememberHouseholdListBefore()" in sheet.substringAfter("fun HouseholdListSheet(").substringBefore("\n}\n"))
    assertFalse("mutableStateOf" in source("HouseholdListDialogs.kt").substringAfter("fun ItemDetails(").substringBefore("\n}\n"))
    assertFalse("mutableStateOf(\"\")" in source("HouseholdListAddPane.kt").substringAfter("fun HouseholdAddPane("))
    assertTrue("val place = rememberStorePlace()" in source("StoreActivity.kt").substringAfter("private fun StoreRoot("))
  }

  private fun source(name: String): String {
    val path = "src/main/java/com/immortal/launcher/$name"
    return listOf(File(path), File("app/$path")).first { it.isFile }.readText()
  }
}
