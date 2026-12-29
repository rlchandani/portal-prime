/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The word typed in Home's search that "Browse all apps" takes along to Apps. */
class AppsSearchHandoffTest {
  @Test fun theWordArrivesTrimmed() = assertEquals("photo frame", appsSearchWord("  photo frame "))

  @Test fun nothingTypedHandsNothingOver() {
    assertNull(appsSearchWord(""))
    assertNull(appsSearchWord("   "))
    assertNull(appsSearchWord("\u0000\n\t\u007f"))
  }

  @Test fun controlCharactersNeverReachApps() = assertEquals("a b c", appsSearchWord("a\nb\u0000c\u0085"))

  @Test fun aVeryLongWordIsCutWithoutSplittingAnEmoji() {
    assertEquals("a".repeat(APPS_SEARCH_WORD_MAX), appsSearchWord("a".repeat(5_000)))
    val before = "a".repeat(APPS_SEARCH_WORD_MAX - 1)
    assertEquals(before, appsSearchWord("$before\uD83D\uDE00"))
  }

  @Test fun appsTakesTheWordOnceEvenWhenItOpensLater() {
    val handoff = AppsSearchHandoff()
    val taken = mutableListOf<String>()
    var appsOpen by mutableStateOf(false)
    HomeComposition().run({ if (appsOpen) LaunchedEffect(handoff) { handoff.collect { taken += it } } }) { settle ->
      handoff.offer("photo")
      settle()
      assertTrue(taken.isEmpty())
      appsOpen = true
      settle()
      assertEquals(listOf("photo"), taken)
      // Apps closed and opened again by hand: the old word is not applied a second time.
      appsOpen = false
      settle()
      appsOpen = true
      settle()
      assertEquals(listOf("photo"), taken)
    }
  }

  @Test fun theSameWordCanBeHandedOverAgainAndAnEmptyOneChangesNothing() {
    val handoff = AppsSearchHandoff()
    val taken = mutableListOf<String>()
    HomeComposition().run({ LaunchedEffect(handoff) { handoff.collect { taken += it } } }) { settle ->
      listOf("photo", "", "photo").forEach { handoff.offer(it); settle() }
      assertEquals(listOf("photo", "photo"), taken)
    }
  }
}
