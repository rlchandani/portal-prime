package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Home crypto widget: a failed fetch must never read as "no coins configured". */
class CryptoWidgetStatusTest {
  private val btc = CryptoFeed.Quote("bitcoin", "BTC", 1.0, null)

  @Test fun noConfiguredCoinsAsksToAddCoins() {
    assertEquals("Add coins to track", CryptoWidgetStatus.message(0, CryptoLoad.Loaded(emptyList())))
  }

  @Test fun beforeTheFirstFetchSaysLoading() {
    assertEquals("Loading…", CryptoWidgetStatus.message(2, CryptoLoad.Loading))
  }

  @Test fun failedFetchWithNoCacheSaysPricesAreUnreachable() {
    assertEquals("Couldn't reach crypto prices", CryptoWidgetStatus.message(2, CryptoLoad.Failed))
  }

  @Test fun validResponseWithoutTheConfiguredCoinsSaysNoPrices() {
    assertEquals("No prices for these coins", CryptoWidgetStatus.message(1, CryptoLoad.Loaded(emptyList())))
  }

  @Test fun pricedCoinsRenderRows() {
    assertNull(CryptoWidgetStatus.message(1, CryptoLoad.Loaded(listOf(btc))))
  }

  @Test fun failuresAndEmptyResultsRetrySoonPricedResultsWaitLong() {
    assertEquals(60_000L, CryptoWidgetStatus.nextRefreshMs(CryptoLoad.Failed))
    assertEquals(60_000L, CryptoWidgetStatus.nextRefreshMs(CryptoLoad.Loaded(emptyList())))
    assertEquals(30L * 60 * 1000, CryptoWidgetStatus.nextRefreshMs(CryptoLoad.Loaded(listOf(btc))))
  }

  @Test fun savedPricesAfterAFailureRetrySoonToo() {
    assertEquals(60_000L, CryptoWidgetStatus.nextRefreshMs(CryptoLoad.Loaded(listOf(btc), atMs = 1L, failed = true)))
    assertNull("they stay visible", CryptoWidgetStatus.message(1, CryptoLoad.Loaded(listOf(btc), atMs = 1L, failed = true)))
  }

  @Test fun quotesOfALoadAreEmptyUnlessLoaded() {
    assertEquals(emptyList<CryptoFeed.Quote>(), CryptoLoad.Failed.quotes)
    assertEquals(listOf(btc), CryptoLoad.Loaded(listOf(btc)).quotes)
  }
}

/** The fetch outcome: no body at all (offline, no cache) is a failure, not an empty coin list. */
class CryptoLoadFromBodyTest {
  private val coins = listOf(CryptoConfig.Coin("bitcoin", "BTC"))

  @Test fun noBodyIsAFailure() {
    assertEquals(CryptoLoad.Failed, CryptoLoad.from(null, coins))
  }

  @Test fun aBodyIsParsedIntoQuotes() {
    val body = """[{"id":"bitcoin","symbol":"btc","current_price":2.0}]"""
    assertEquals(CryptoLoad.Loaded(listOf(CryptoFeed.Quote("bitcoin", "BTC", 2.0, null))), CryptoLoad.from(body, coins))
  }

  @Test fun aValidEmptyArrayIsLoadedEmpty() {
    assertEquals(CryptoLoad.Loaded(emptyList()), CryptoLoad.from("[]", coins))
  }

  @Test fun noConfiguredCoinsIsLoadedEmptyWithoutAFetch() {
    assertEquals(CryptoLoad.Loaded(emptyList()), CryptoLoad.from(null, emptyList()))
  }
}
