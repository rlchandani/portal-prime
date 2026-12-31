/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The search on Home and in Apps: what a typed text finds, and when it says that there is nothing. */
class SearchWordsTest {
  private fun finds(typed: String, name: String) =
      assertTrue("“$typed” should find “$name”", SearchWords.matches(name, typed))

  private fun misses(typed: String, name: String) =
      assertFalse("“$typed” should not find “$name”", SearchWords.matches(name, typed))

  @Test fun spacesDontMatter() {
    finds("you tube", "YouTube")
    finds("youtube", "You Tube")
    finds("  you   tube ", "YouTube")
    finds("homeassistant", "Home Assistant")
    finds("home", "Smart\u00A0Home")
  }

  @Test fun aShortWordIsNotFoundAcrossTheGapBetweenTwoWords() {
    misses("ea", "Home Assistant")
    misses("eas", "Home Assistant")
    finds("ea", "Weather")
    finds("meas", "Home Assistant")
    finds("u t", "YouTube")
    finds("y ou", "YouTube")
  }

  @Test fun theGreekSigmaIsTheSameAtTheEndOfAWord() {
    finds("ΟΔΟΣ", "Οδοσήμανση")
    finds("οδος", "Οδοσήμανση")
    finds("οδοσ", "ΟΔΟΣ")
  }

  @Test fun wordsMayComeInAnyOrder() {
    finds("assistant home", "Home Assistant")
    finds("as ho", "Home Assistant")
    misses("assistant away", "Home Assistant")
  }

  @Test fun accentsAndCapitalsDontMatterOnEitherSide() {
    finds("cafe", "Café")
    finds("CAFÉ", "cafe")
    finds("cafe\u0301", "Café")
    finds("malmo", "Malmø")
    finds("strasse", "Straße")
    finds("istanbul", "İstanbul")
  }

  @Test fun hyphensAndApostrophesDontMatterOnEitherSide() {
    finds("wifi", "Wi-Fi")
    finds("wi-fi", "WiFi")
    finds("wi fi", "Wi‑Fi")
    finds("mcdonalds", "McDonald’s")
    finds("mcdonald's", "McDonald’s")
  }

  @Test fun otherSignsStillCount() {
    finds("com.google", "Maps com.google.maps")
    misses("com google.x", "Maps com.google.maps")
    finds("-", "Wi-Fi")
    misses("-", "YouTube")
  }

  @Test fun typingMistakesAndStrangersFindNothing() {
    misses("yuotube", "YouTube")
    misses("zzz", "YouTube")
    misses("tube you too", "YouTube")
  }

  @Test fun nothingTypedFitsEverything() {
    finds("", "YouTube")
    finds("   ", "YouTube")
  }

  @Test fun theOrderStays() {
    val list = SearchList(listOf("Tube Map", "Clock", "YouTube", "Café")) { it }
    assertEquals(listOf("Tube Map", "YouTube"), list.find("tube"))
    assertEquals(listOf("Tube Map", "Clock", "YouTube", "Café"), list.find(" "))
    assertEquals(emptyList<String>(), list.find("zzz"))
  }

  @Test fun theNamesAreMadeReadyOnceAndNotBeforeSomethingIsTyped() {
    var read = 0
    val list = SearchList(listOf("YouTube", "Café")) { read++; it }
    list.find("")
    assertEquals("only opened", 0, read)
    for (typed in listOf("c", "ca", "caf", "cafe")) list.find(typed)
    assertEquals(2, read)
  }

  @Test fun allAppsAreOfferedForMoreThanFitAndWhenNothingWasFound() {
    assertFalse(homeSearchOffersAllApps(matches = 1, nothing = null))
    assertFalse(homeSearchOffersAllApps(matches = HOME_SEARCH_APPS, nothing = null))
    assertTrue(homeSearchOffersAllApps(matches = HOME_SEARCH_APPS + 1, nothing = null))
    assertTrue("Apps also finds folders and package names", homeSearchOffersAllApps(matches = 0, nothing = "Nothing found"))
    assertFalse("settings were found, or are still being read", homeSearchOffersAllApps(matches = 0, nothing = null))
  }

  @Test fun nothingFoundIsSaidOnlyWhenBothListsAreKnownAndEmpty() {
    val none = emptyList<String>()
    val some = listOf("x")
    assertEquals("Nothing found for “zzz”.", homeSearchNothing(" zzz ", appsKnown = true, apps = none, settings = none))
    assertNull("the settings are still being read", homeSearchNothing("zzz", appsKnown = true, apps = none, settings = null))
    assertNull("the apps are still being read", homeSearchNothing("zzz", appsKnown = false, apps = none, settings = none))
    assertNull(homeSearchNothing("zzz", appsKnown = true, apps = some, settings = none))
    assertNull(homeSearchNothing("zzz", appsKnown = true, apps = none, settings = some))
    assertNull("an empty field", homeSearchNothing("  ", appsKnown = true, apps = none, settings = none))
  }
}
