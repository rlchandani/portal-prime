/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home's search dialog while the settings index is still being built, and once it is there. */
class HomeSettingsSearchTest {
  private val brightness = ApprovedSettingsSearchResult("Brightness", "display", "display.brightness")
  private val volume = ApprovedSettingsSearchResult("Volume", "sounds", "chime.volume")

  @Test fun aQueryTypedBeforeTheIndexIsReadyHasNoAnswerYetRatherThanNoResults() {
    assertNull(homeSettingsResults(null, "brightness"))
    assertEquals(emptyList<ApprovedSettingsSearchResult>(), homeSettingsResults(listOf(brightness), "zzz"))
  }

  @Test fun anEmptyQueryListsNothing() {
    assertEquals(emptyList<ApprovedSettingsSearchResult>(), homeSettingsResults(listOf(brightness), ""))
    assertEquals(emptyList<ApprovedSettingsSearchResult>(), homeSettingsResults(listOf(brightness), "  "))
  }

  @Test fun anIndexReadyLateAnswersTheQueryAlreadyTyped() {
    val ready = CompletableDeferred<List<ApprovedSettingsSearchResult>>()
    var query by mutableStateOf("")
    val seen = mutableListOf<List<ApprovedSettingsSearchResult>?>()
    HomeComposition().run({
      val index by rememberHomeSettingsIndex { ready.await() }
      seen += homeSettingsResults(index, query)
    }) { settle ->
      settle()
      query = "bright"
      settle()
      assertTrue("answered before the index was there: $seen", seen.all { it == null })
      ready.complete(listOf(brightness, volume))
      settle()
      assertEquals(listOf(brightness), seen.last())
      assertTrue("showed no results on the way: $seen", seen.none { it != null && it.isEmpty() })
    }
  }

  @Test fun everyOpeningReadsTheSettingsAsTheyAreThen() {
    var rows = listOf(brightness)
    var open by mutableStateOf(true)
    var shown: List<ApprovedSettingsSearchResult>? = null
    HomeComposition().run({
      if (open) {
        val index by rememberHomeSettingsIndex { rows }
        shown = index
      }
    }) { settle ->
      settle()
      assertEquals(listOf(brightness), shown)
      open = false
      settle()
      rows = listOf(volume)
      open = true
      settle()
      assertEquals(listOf(volume), shown)
    }
  }

  @Test fun theIndexIsBuiltAwayFromTheDrawingThread() {
    var builder: Thread? = null
    kotlinx.coroutines.runBlocking { loadHomeSettingsIndex { builder = Thread.currentThread(); listOf(volume) } }
    assertTrue(builder != null)
    assertNotSame(Thread.currentThread(), builder)
  }
}
