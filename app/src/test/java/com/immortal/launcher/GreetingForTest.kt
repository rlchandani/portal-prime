/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Locks in the time-of-day → greeting mapping. Regression guard for the stale-Home bug where Home showed
 * "Good morning" at 15:41: the mapping itself is correct (15 → afternoon); the freeze was that the hour was never
 * re-read. This proves the boundaries so a future edit can't silently shift them.
 */
class GreetingForTest {
  private val w = WelcomeConfig.Settings()

  @Test fun morningFiveToEleven() {
    assertEquals("Good morning", greetingFor(5, w))
    assertEquals("Good morning", greetingFor(11, w))
  }

  @Test fun afternoonTwelveToSixteen() {
    assertEquals("Good afternoon", greetingFor(12, w))
    assertEquals("Good afternoon", greetingFor(15, w)) // the exact bug: 3:41 PM must be afternoon
    assertEquals("Good afternoon", greetingFor(16, w))
  }

  @Test fun eveningSeventeenToTwentyOne() {
    assertEquals("Good evening", greetingFor(17, w))
    assertEquals("Good evening", greetingFor(21, w))
  }

  @Test fun nightWrapsAroundMidnight() {
    assertEquals("Good night", greetingFor(22, w))
    assertEquals("Good night", greetingFor(0, w))
    assertEquals("Good night", greetingFor(4, w))
  }
}
