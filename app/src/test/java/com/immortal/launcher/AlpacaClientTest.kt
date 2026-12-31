/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure parsing of Alpaca stock-snapshot and options-snapshot responses (no network). */
class AlpacaClientTest {

  private val stockBody =
      """
      {
        "AAPL": {
          "latestTrade": {"p": 190.50},
          "dailyBar": {"c": 191.00},
          "prevDailyBar": {"c": 188.00}
        },
        "MSFT": {
          "latestTrade": {"p": 410.00},
          "prevDailyBar": {"c": 400.00}
        }
      }
      """.trimIndent()

  @Test
  fun `stock quotes compute change from prev close, in order`() {
    val quotes = AlpacaClient.parseStockQuotes(stockBody, listOf("AAPL", "MSFT"))
    assertEquals(listOf("AAPL", "MSFT"), quotes.map { it.symbol })
    assertEquals(190.50, quotes[0].last, 0.001)
    assertEquals(190.50 - 188.00, quotes[0].change, 0.001)
    assertEquals((190.50 - 188.00) / 188.00 * 100, quotes[0].changePct, 0.001)
    // MSFT has no latestTrade -> falls back nowhere for last, but has dailyBar? No -> uses latestTrade.
    assertEquals(410.00, quotes[1].last, 0.001)
    assertEquals(2.5, quotes[1].changePct, 0.01)
  }

  @Test
  fun `symbols absent from response are dropped`() {
    val quotes = AlpacaClient.parseStockQuotes(stockBody, listOf("AAPL", "TSLA"))
    assertEquals(1, quotes.size)
    assertEquals("AAPL", quotes[0].symbol)
  }

  private fun dayOf(snapshot: String): LocalDate? =
      AlpacaClient.parseStockQuotes("""{"AAPL": {$snapshot, "prevDailyBar": {"c": 188.0}}}""", listOf("AAPL")).single().day

  @Test
  fun `a quote's day is the New York day of its trade`() {
    val friday = LocalDate.of(2026, 11, 20)
    val bar = """"dailyBar": {"c": 191.0, "t": "2026-11-20T05:00:00Z"}"""
    assertEquals(friday, dayOf(""""latestTrade": {"p": 190.5, "t": "2026-11-20T20:59:59.123456789Z"}, $bar"""))
    // 7:30 PM in New York is already Saturday in UTC.
    assertEquals(friday, dayOf(""""latestTrade": {"p": 190.5, "t": "2026-11-21T00:30:00Z"}, $bar"""))
    assertEquals("no trade", friday, dayOf(bar))
    assertEquals("no bar", friday, dayOf(""""latestTrade": {"p": 190.5, "t": "2026-11-20T20:59:59Z"}"""))
  }

  @Test
  fun `a quote has no day without a time, or when its change spans two days`() {
    assertNull(AlpacaClient.parseStockQuotes(stockBody, listOf("AAPL")).single().day)
    assertNull(dayOf(""""latestTrade": {"p": 190.5, "t": "soon"}"""))
    // Monday before the opening: today's trade, but the bars are still Friday's and Thursday's.
    assertNull(dayOf(""""latestTrade": {"p": 190.5, "t": "2026-11-23T13:30:00Z"}, "dailyBar": {"c": 191.0, "t": "2026-11-20T05:00:00Z"}"""))
  }

  private val optionsBody =
      """
      {
        "snapshots": {
          "AAPL241220C00300000": {
            "latestTrade": {"p": 5.10},
            "latestQuote": {"bp": 5.00, "ap": 5.20},
            "impliedVolatility": 0.337,
            "greeks": {"delta": 0.25, "gamma": 0.01, "theta": -0.05, "vega": 0.1, "rho": 0.02}
          },
          "AAPL241220C00320000": {
            "latestQuote": {"bp": 2.00, "ap": 2.20},
            "greeks": {"delta": 0.12}
          },
          "AAPL241220C00280000": {
            "latestQuote": {"bp": 9.00, "ap": 9.40}
          }
        },
        "next_page_token": "abc123"
      }
      """.trimIndent()

  @Test
  fun `option chain parses greeks, iv, quotes and next token`() {
    val (contracts, next) = AlpacaClient.parseOptionChain(optionsBody)
    assertEquals("abc123", next)
    assertEquals(3, contracts.size)
    val c = contracts.first { it.symbol == "AAPL241220C00300000" }
    assertEquals(0.25, c.delta!!, 0.001)
    assertEquals(0.337, c.impliedVolatility!!, 0.001)
    assertEquals(5.00, c.bid!!, 0.001)
    assertEquals(5.20, c.ask!!, 0.001)
    assertEquals(5.10, c.last!!, 0.001)
  }

  @Test
  fun `contract without greeks keeps null delta, not dropped here`() {
    val (contracts, _) = AlpacaClient.parseOptionChain(optionsBody)
    val noGreeks = contracts.first { it.symbol == "AAPL241220C00280000" }
    assertNull(noGreeks.delta)
    assertNull(noGreeks.impliedVolatility)
  }

  @Test
  fun `an options answer without snapshots is empty and has no next page`() {
    val (contracts, next) = AlpacaClient.parseOptionChain("{}")
    assertTrue(contracts.isEmpty())
    assertNull(next)
  }
}
