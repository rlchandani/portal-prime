/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.junit.Assert.assertEquals
import org.junit.Test

/** The retry steps of the crypto card on its real refresh loop. */
class CryptoRetryTest {
  private val home = HomeComposition()

  @Test fun hidingAndShowingThePageKeepsTheStepAndNewPricesStartAgain() {
    val coins = listOf(CryptoConfig.Coin("bitcoin", "BTC"))
    val good = CryptoLoad.Loaded(listOf(CryptoFeed.Quote("bitcoin", "BTC", 1.0, null)), atMs = 1L)
    var active by mutableStateOf(true)
    var answer: CryptoLoad = CryptoLoad.Failed
    var requests = 0
    home.run({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active) {
        keptCryptoPrices(coins, online = { true }) { requests++; answer }
      }
    }) { settle ->
      suspend fun requestsAfterReturnAt(minute: Long): Int {
        active = false
        settle()
        home.elapsed = minute * 60_000L
        active = true
        settle()
        return requests
      }
      settle()
      assertEquals(1, requests)
      assertEquals("one minute after the first failure", 2, requestsAfterReturnAt(1))
      assertEquals("the second wait is two minutes", 2, requestsAfterReturnAt(2))
      assertEquals(3, requestsAfterReturnAt(3))
      assertEquals("the third is five", 3, requestsAfterReturnAt(7))
      answer = good
      assertEquals(4, requestsAfterReturnAt(8))
      answer = CryptoLoad.Failed
      assertEquals("half an hour after new prices", 4, requestsAfterReturnAt(37))
      assertEquals(5, requestsAfterReturnAt(38))
      assertEquals("the steps start again at one minute", 6, requestsAfterReturnAt(39))
    }
  }

  @Test fun theNetworkComingBackEndsTheWaitWithAndWithoutSavedPrices() {
    val coins = listOf(CryptoConfig.Coin("bitcoin", "BTC"))
    val old = CryptoLoad.Loaded(listOf(CryptoFeed.Quote("bitcoin", "BTC", 1.0, null)), atMs = 1L, failed = true)
    for (answer in listOf(CryptoLoad.Failed, old)) {
      var active by mutableStateOf(true)
      var online = false
      var requests = 0
      HomeComposition().run({
        CompositionLocalProvider(LocalApprovedLauncherPageActive provides active) {
          keptCryptoPrices(coins, online = { online }) { requests++; answer }
        }
      }) { settle ->
        suspend fun leaveAndReturn() {
          active = false
          settle()
          active = true
          settle()
        }
        settle()
        leaveAndReturn()
        assertEquals("still offline, so the wait goes on: $answer", 1, requests)
        online = true
        leaveAndReturn()
        assertEquals("asked at once: $answer", 2, requests)
        leaveAndReturn()
        assertEquals("an outage of the prices alone starts no burst: $answer", 2, requests)
      }
    }
  }
}
