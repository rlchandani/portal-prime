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
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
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

    /** Only what fits in Android's Bundle: text or nothing. Anything else fails the test when it is composed. */
    private fun fits(value: Any): Boolean = value is String || (value is MutableState<*> && (value.value == null || value.value is String))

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
    assertFalse("mutableStateOf(\"\")" in source("HouseholdListAddPane.kt").substringAfter("fun HouseholdAddPane("))
    assertTrue("val place = rememberStorePlace()" in source("StoreActivity.kt").substringAfter("private fun StoreRoot("))
  }

  private fun source(name: String): String {
    val path = "src/main/java/com/immortal/launcher/$name"
    return listOf(File(path), File("app/$path")).first { it.isFile }.readText()
  }
}
