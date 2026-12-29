/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.memory

import com.immortal.launcher.CryptoConfig
import org.junit.Assert.assertEquals
import org.junit.Test

/** A learned coin's price has no time beside it, so an old one must go. */
class LearnedCoinAgeTest {
  private companion object {
    const val MINUTE = 60_000L
    const val START = 1_000_000_000_000L
  }

  private fun prices(id: String, nowMs: Long, body: String?): List<Double> =
      InterestWidgetsHome.coins(listOf(CryptoConfig.Coin(id, "")), nowMs) { body }.map { it.usd }

  private fun body(id: String, usd: Double) = """[{"id":"$id","symbol":"gen","current_price":$usd}]"""

  @Test fun aFailureKeepsALearnedPriceOnlyWhileItIsFresh() {
    val id = "generated-fresh"
    assertEquals(listOf(2.0), prices(id, START, body(id, 2.0)))
    assertEquals(listOf(2.0), prices(id, START + 6 * MINUTE, null))
    assertEquals(listOf(2.0), prices(id, START + 36 * MINUTE, null))
    assertEquals(emptyList<Double>(), prices(id, START + 36 * MINUTE + 1, null))
    assertEquals("back online", listOf(3.0), prices(id, START + 37 * MINUTE, body(id, 3.0)))
  }

  @Test fun aFailureNeverShowsThePriceOfOtherCoins() {
    val id = "generated-one"
    prices(id, START, body(id, 2.0))
    assertEquals(emptyList<Double>(), prices("generated-two", START + MINUTE, null))
  }
}
