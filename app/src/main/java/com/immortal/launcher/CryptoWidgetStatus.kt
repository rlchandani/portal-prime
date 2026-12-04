/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

/** One crypto fetch outcome: a failed request with nothing cached is not "no coins". */
internal sealed interface CryptoLoad {
  val quotes: List<CryptoFeed.Quote> get() = emptyList()

  data object Loading : CryptoLoad
  data object Failed : CryptoLoad
  data class Loaded(override val quotes: List<CryptoFeed.Quote>) : CryptoLoad

  companion object {
    /** [body] is the fresh or cached markets response; null means the request failed with no cache. */
    fun from(body: String?, coins: List<CryptoConfig.Coin>): CryptoLoad = when {
      coins.isEmpty() -> Loaded(emptyList())
      body == null -> Failed
      else -> Loaded(CryptoFeed.parse(body, coins))
    }
  }
}

/** What the Home crypto widget says instead of rows, and how soon it asks again. */
internal object CryptoWidgetStatus {
  private const val RETRY_MS = 60_000L
  private const val REFRESH_MS = 30L * 60 * 1000

  /** The message shown in place of rows, or null when there are priced coins to list. */
  fun message(configuredCoins: Int, load: CryptoLoad): String? = when {
    configuredCoins == 0 -> "Add coins to track"
    load is CryptoLoad.Loading -> "Loading…"
    load is CryptoLoad.Failed -> "Couldn't reach crypto prices"
    load.quotes.isEmpty() -> "No prices for these coins"
    else -> null
  }

  fun nextRefreshMs(load: CryptoLoad): Long = if (load.quotes.isEmpty()) RETRY_MS else REFRESH_MS
}
