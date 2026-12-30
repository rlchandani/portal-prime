/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Holding + or − in Home's "Custom timer". */
class HoldStepsTest {
  /** The values while the button stays down, until there is nothing more to do. */
  private fun held(start: Int, up: Boolean, next: (Int, Boolean, Int) -> Int?): List<Int> {
    val values = mutableListOf<Int>()
    var value = start
    while (values.size < 500) {
      value = next(value, up, values.size) ?: return values
      values += value
    }
    throw AssertionError("it never stops from $start")
  }

  private fun minutes(start: Int, up: Boolean) = held(start, up, HoldSteps::minutes)
  private fun seconds(start: Int, up: Boolean) = held(start, up, HoldSteps::seconds)

  @Test fun tenSingleMinutesThenFives() {
    assertEquals((6..15).toList() + listOf(20, 25, 30), minutes(5, up = true).take(13))
    assertEquals("lands on the fives", (8..17).toList() + listOf(20, 25, 30), minutes(7, up = true).take(13))
    assertEquals((92 downTo 83).toList() + listOf(80, 75), minutes(93, up = false).take(12))
    assertEquals((89 downTo 80).toList() + listOf(75, 70), minutes(90, up = false).take(12))
  }

  @Test fun minutesStopAtBothEnds() {
    assertEquals(listOf(179, 180), minutes(178, up = true))
    assertEquals(listOf(2, 1, 0), minutes(3, up = false))
    for (start in 0..HoldSteps.MAX_MINUTES) {
      if (start < HoldSteps.MAX_MINUTES) assertEquals(HoldSteps.MAX_MINUTES, minutes(start, up = true).last())
      if (start > 0) assertEquals(0, minutes(start, up = false).last())
    }
    assertNull(HoldSteps.minutes(HoldSteps.MAX_MINUTES, up = true, done = 0))
    assertNull(HoldSteps.minutes(0, up = false, done = 0))
  }

  /** They run round, but a held button stops at 0 instead of racing past it. */
  @Test fun secondsStopWhenTheyReachZero() {
    assertEquals(listOf(50, 55, 0), seconds(45, up = true))
    assertEquals(listOf(5, 0), seconds(10, up = false))
    assertEquals("once round", (5..55 step 5).toList() + 0, seconds(0, up = true))
    assertEquals((55 downTo 0 step 5).toList(), seconds(0, up = false))
  }

  /** The steps a press of [ms] makes by itself; without any, the lift is a tap. */
  private fun steps(ms: Long): Int {
    var done = 0
    var at = HoldSteps.waitMs(0)
    while (at <= ms) at += HoldSteps.waitMs(++done)
    return done
  }

  @Test fun aSlowPressIsOneStep() {
    assertEquals("a tap", 0, steps(499))
    assertEquals(1, steps(500))
    assertEquals("a slow finger", 1, steps(800))
    assertTrue("a hold is running after a second", steps(1_000) >= 3)
  }

  @Test fun aLongTimerTakesAFewSeconds() {
    val ninety = minutes(5, up = true).indexOf(90) + 1
    val took = (0 until ninety).sumOf { HoldSteps.waitMs(it) }
    assertTrue("5 to 90 minutes takes $took ms", took in 3_000L..6_000L)
  }
}
