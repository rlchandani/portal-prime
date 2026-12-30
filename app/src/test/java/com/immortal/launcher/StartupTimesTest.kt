/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class StartupTimesTest {
  private var clockNs = 0L

  @Test fun theLineNamesTheWatchedStepsTheLongestAndTheTotal() {
    val times = StartupStepTimes { clockNs }
    listOf("Chimes" to 2L, "HouseholdBus" to 40L, "HouseholdList" to 12L, "Chores" to 5L, "Reminders" to 3L).forEach { (name, ms) ->
      times.time(name) { clockNs += ms * 1_000_000 }
    }
    assertEquals("steps=5 all_us=62000 longest=HouseholdBus longest_us=40000 three_us=20000 " +
        "HouseholdList_us=12000 Chores_us=5000 Reminders_us=3000 Chimes_us=2000", times.line())
  }

  @Test fun aStepThatNeverRanCountsAsNothing() {
    assertEquals("steps=0 all_us=0 longest=- longest_us=0 three_us=0 HouseholdList_us=0 Chores_us=0 Reminders_us=0 Chimes_us=0",
        StartupStepTimes { clockNs }.line())
  }

  @Test fun aFailingStepStillFails() {
    val times = StartupStepTimes { clockNs }
    try {
      times.time("Chores") { throw IllegalStateException("boom") }
      fail("the step's exception propagates")
    } catch (expected: IllegalStateException) {
      assertTrue(times.line().startsWith("steps=0 "))
    }
  }

  @Test fun theWatchedNamesAreStillSteps() {
    val app = listOf("src/main/java", "app/src/main/java").map { java.io.File(it, "com/immortal/launcher/ImmortalApp.kt") }
        .first { it.exists() }.readText()
    (StartupStepTimes.WATCHED + StartupStepTimes.CHIMES).forEach { assertTrue(it, "StartupStep(\"$it\")" in app) }
  }

  @Test fun mainBlocksKeepTheLongestAndCountTheSlowOnes() {
    val blocks = MainBlocks { clockNs }
    listOf(4L, 70L, 20L).forEach { ms ->
      blocks.onPrinted(">>>>> Dispatching to Handler")
      clockNs += ms * 1_000_000
      blocks.onPrinted("<<<<< Finished to Handler")
      clockNs += 500_000_000 // idle time between two messages is no block
    }
    assertEquals("messages=3 longest_us=70000 over_16ms=2 over_50ms=1", blocks.line())
  }

  @Test fun theEndOfAMessageThatWasNotSeenToStartIsIgnored() {
    val blocks = MainBlocks { clockNs }
    clockNs = 9_000_000_000
    blocks.onPrinted("<<<<< Finished to Handler")
    assertEquals("messages=0 longest_us=0 over_16ms=0 over_50ms=0", blocks.line())
  }
}
