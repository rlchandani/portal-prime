/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Closing in 5 s" after a call: it counts, and it closes when the count is over, not before and not later. */
class CallClosingCountTest {
  private val home = HomeComposition()
  private var id by mutableStateOf("one")
  private var gate = CompletableDeferred<Unit>()
  private var asked = 0L
  private var shown = 0
  private var closed = 0
  private var registry = SaveableStateRegistry(null) { true }

  private val page: @Composable () -> Unit = {
    CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
      shown = rememberClosing(id, 5_000L, wait = { asked = it; gate.await() }) { closed++ }.value
    }
  }

  /** The wait is over, [late] ms after it should have been. */
  private suspend fun pass(settle: suspend () -> Unit, late: Long = 0L) {
    home.elapsed += asked + late
    val over = gate
    gate = CompletableDeferred()
    over.complete(Unit)
    settle()
  }

  @Test fun countsDownAndClosesAtTheEnd() {
    home.elapsed = 70_000L
    home.run(page) { settle ->
      settle()
      for (second in 5 downTo 1) {
        assertEquals(second to 0, shown to closed)
        assertEquals(70_000L + (5 - second) * 1_000L, home.elapsed)
        pass(settle)
      }
      assertEquals("closed once, when the last second is over", 1 to 75_000L, closed to home.elapsed)
    }
  }

  @Test fun aLateStepIsMadeGood() {
    home.run(page) { settle ->
      settle()
      pass(settle, late = 1_300L)
      assertEquals("2.7 s are left", 3 to 700L, shown to asked)
      pass(settle)
      assertEquals(2 to 1_000L, shown to asked)
      pass(settle)
      pass(settle)
      assertEquals(1 to 5_000L, closed to home.elapsed)
    }
  }

  @Test fun aPageMadeAnewGoesOnCounting() {
    var saved: Map<String, List<Any?>> = emptyMap()
    home.run(page) { settle ->
      settle()
      pass(settle)
      pass(settle)
      assertEquals(3, shown)
      saved = registry.performSave()
    }
    gate = CompletableDeferred()
    registry = SaveableStateRegistry(saved) { true }
    home.run(page) { settle ->
      settle()
      assertEquals(3 to 0, shown to closed)
      repeat(3) { pass(settle) }
      assertEquals(1 to 5_000L, closed to home.elapsed)
    }
  }

  @Test fun theNextCallHasItsOwnFiveSeconds() {
    home.run(page) { settle ->
      settle()
      pass(settle)
      pass(settle)
      id = "two"
      settle()
      assertEquals(5 to 0, shown to closed)
      repeat(4) { pass(settle) }
      assertEquals(1 to 0, shown to closed)
      pass(settle)
      assertEquals(1 to 7_000L, closed to home.elapsed)
    }
  }
}
