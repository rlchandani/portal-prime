/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.ComponentName
import androidx.compose.ui.graphics.ImageBitmap
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** What a typed text finds in the Store, and among the apps that can open after the screensaver. */
class StoreSearchTest {
  private fun app(name: String, category: String = "Tools", description: String = "", author: String? = null) =
      CatalogApp(name = name, packageName = "sample.$name", source = "url", fdroidId = null, apkUrl = null,
          versionCode = null, description = description, category = category, author = author)

  private val player = app("Clip Player", "Media & Entertainment", "Plays films. Works with F-Droid.", "Zoë Example")
  private val fdroid = app("F-Droid", "Utilities", "A shop for free apps")
  private val cafe = app("Café Finder", "Maps", "Shows each atlas page")
  private val store = storeSearch(listOf(player, fdroid, cafe))

  private fun found(typed: String) = store.find(typed).map { it.name }

  @Test fun aHyphenIsNotNeeded() {
    val both = listOf("Clip Player", "F-Droid")
    for (typed in listOf("fdroid", "f droid", "f-droid", "F-DROID")) assertEquals(typed, both, found(typed))
  }

  @Test fun wordsMayBeSwappedAndComeFromDifferentTexts() {
    assertEquals(listOf("Clip Player"), found("player clip"))
    assertEquals(listOf("Clip Player"), found("films media"))
    assertEquals("one of the words is nowhere", emptyList<String>(), found("player atlas"))
  }

  @Test fun accentsDontMatter() {
    assertEquals(listOf("Café Finder"), found("cafe"))
    assertEquals(listOf("Café Finder"), found("CAFÉ"))
    assertEquals("the author", listOf("Clip Player"), found("zoe"))
  }

  @Test fun nothingTypedShowsTheWholeCatalogAndNonsenseNothing() {
    val all = listOf("Clip Player", "F-Droid", "Café Finder")
    assertEquals(all, found(""))
    assertEquals(all, found("   "))
    assertEquals(emptyList<String>(), found("zzz"))
  }

  @Test fun theCatalogOrderStaysEvenWhenOnlyALaterAppHasItInItsName() {
    assertEquals(listOf("Clip Player", "F-Droid"), found("droid"))
  }

  @Test fun aWordRunsAcrossTheSpacesOfANameButNotOfASentenceOrIntoTheNextText() {
    assertEquals(listOf("Clip Player"), found("clipplayer"))
    assertEquals("each atlas", emptyList<String>(), found("chat"))
    assertEquals("Café Finder, Maps", emptyList<String>(), found("findermaps"))
    assertEquals("a sentence can still be typed", listOf("Café Finder"), found("each atlas page"))
  }

  private fun installed(label: String, pkg: String): AppEntry {
    val component = mock(ComponentName::class.java)
    `when`(component.packageName).thenReturn(pkg)
    return AppEntry(label, component, mock(ImageBitmap::class.java))
  }

  @Test fun theAppAfterTheScreensaverIsFoundTheSameWay() {
    val search = dismissAppSearch(listOf(installed("Home Assistant", "sample.companion"),
        installed("F-Droid", "sample.shop"), installed("Café", "sample.coffee")))
    fun names(typed: String) = search.find(typed).map { it.label }
    assertEquals(listOf("Home Assistant"), names("assistant home"))
    assertEquals(listOf("F-Droid"), names("f droid"))
    assertEquals(listOf("F-Droid"), names("fdroid"))
    assertEquals(listOf("Café"), names("cafe"))
    assertEquals("by package", listOf("F-Droid"), names("sample.shop"))
    assertEquals(listOf("Home Assistant", "F-Droid", "Café"), names(""))
    assertEquals(emptyList<String>(), names("zzz"))
  }
}
