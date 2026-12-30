/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import java.util.Locale
import java.util.TimeZone

/** One crypto fetch outcome: a failed request with nothing cached is not "no coins". */
internal sealed interface CryptoLoad {
  val quotes: List<CryptoFeed.Quote> get() = emptyList()

  data object Loading : CryptoLoad
  data object Failed : CryptoLoad

  /** [quotes] as read at [atMs] (wall clock, null when unknown); [failed] when the latest request brought nothing newer. */
  data class Loaded(
      override val quotes: List<CryptoFeed.Quote>,
      val atMs: Long? = null,
      val failed: Boolean = false,
  ) : CryptoLoad

  companion object {
    /** [body] is the fresh or cached markets response; null means the request failed with no cache. */
    fun from(
        body: String?,
        coins: List<CryptoConfig.Coin>,
        atMs: Long? = null,
        failed: Boolean = false,
    ): CryptoLoad = when {
      coins.isEmpty() -> Loaded(emptyList())
      body == null -> Failed
      else -> Loaded(CryptoFeed.parse(body, coins), atMs, failed)
    }
  }
}

/**
 * The rows that fit the crypto card. [more] is false when even "N more coins" would cost the last price; [priceOnly]
 * leaves out the second line of the row, with the change.
 */
internal data class CryptoFit(val rows: Int, val more: Boolean = true, val priceOnly: Boolean = false)

/** What the Home crypto widget says instead of or above its rows, which rows fit, and how soon it asks again. */
internal object CryptoWidgetStatus {
  private const val REFRESH_MS = 30L * 60 * 1000
  /** An ordinary refresh takes a moment, and a clock is corrected by seconds; the time must not flash up for that. */
  private const val GRACE_MS = 60_000L
  /** Prices may come from the cache at the end of its time and then wait a whole refresh: up to here they are not old. */
  internal const val FRESH_MS = CryptoFeed.TTL_MS + REFRESH_MS + GRACE_MS
  /** For old prices whose time is unknown, or ahead of a clock that was set back. */
  private const val UNKNOWN_TIME = "As of earlier"
  private const val PRICE_LINE_SP = 35f
  private const val CHANGE_LINE_SP = 24f

  /** The message shown in place of rows, or null when there are priced coins to list. */
  fun message(configuredCoins: Int, load: CryptoLoad): String? = when {
    configuredCoins == 0 -> "Add coins to track"
    load is CryptoLoad.Loading -> "Loading…"
    load is CryptoLoad.Failed -> "Couldn't reach crypto prices"
    load.quotes.isEmpty() -> "No prices for these coins"
    else -> null
  }

  /** Whether the latest request brought nothing, with or without saved prices to show. */
  fun failed(load: CryptoLoad): Boolean = load is CryptoLoad.Failed || (load is CryptoLoad.Loaded && load.failed)

  /** Requests in a row without new prices, [before] this [load]. */
  fun misses(before: Int, load: CryptoLoad): Int =
      if (load is CryptoLoad.Loaded && load.quotes.isNotEmpty() && !load.failed) 0 else before + 1

  /** Time to the next request after [misses] in a row, with the steps of Stocks. */
  fun nextRefreshMs(misses: Int): Long = if (misses == 0) REFRESH_MS else pricesRetryMs(misses)

  /**
   * Whether the prices need their time: their refresh failed, or is overdue because Home was not in front. Told from
   * the clock, so it is right in the first picture after a return, before any request.
   */
  private fun older(load: CryptoLoad.Loaded, nowMs: Long): Boolean =
      load.failed || (load.atMs != null && nowMs - load.atMs !in -GRACE_MS..FRESH_MS)

  /** "As of 9:41 AM" ([pricesAsOf]); null without prices, and while they are from the latest refresh. */
  fun timeText(
      load: CryptoLoad,
      nowMs: Long,
      use24: Boolean,
      zone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault(),
  ): String? {
    if (load !is CryptoLoad.Loaded || load.quotes.isEmpty() || !older(load, nowMs)) return null
    val atMs = load.atMs?.takeIf { it <= nowMs + GRACE_MS } ?: return UNKNOWN_TIME
    return pricesAsOf(minOf(atMs, nowMs), nowMs, use24, zone, locale)
  }

  /** Time until the card must be drawn again: when the prices become overdue, or a new day changes the words. */
  fun redrawInMs(load: CryptoLoad, nowMs: Long, zone: TimeZone = TimeZone.getDefault()): Long? {
    if (load !is CryptoLoad.Loaded || load.quotes.isEmpty()) return null
    if (older(load, nowMs)) return olderPricesRedrawMs(nowMs, zone)
    val atMs = load.atMs ?: return null
    return (atMs + FRESH_MS + 1 - nowMs).coerceIn(1L, PRICES_REDRAW_MS)
  }

  /**
   * The line with the [time] of the household's own first [maxRows] coins, null when they need none. With learned coins
   * in the card (not [alone]) it names its coins, as in Stocks: "As of 9:41 AM: BTC, ETH".
   */
  fun asOf(load: CryptoLoad, time: String?, maxRows: Int, alone: Boolean): String? {
    val names = load.quotes.take(maxRows).map { it.symbol }
    if (time == null || names.isEmpty()) return null
    return if (alone) time else "$time: ${names.joinToString(", ")}"
  }

  /**
   * The rows of [total] that fit [heightDp]. Under the time of [older] prices, which takes height, rows are counted at
   * their real height for [fontScale], and the last price stays: first without "N more coins", then without its change.
   */
  fun fit(total: Int, heightDp: Float, maxRows: Int, older: Boolean, fontScale: Float): CryptoFit {
    val larger = if (older) (fontScale - 1f).coerceAtLeast(0f) else 0f
    val rowDp = CRYPTO_ROW_DP + (PRICE_LINE_SP + CHANGE_LINE_SP) * larger
    val rows = homeRowsVisibleCount(total, heightDp, rowDp, CRYPTO_GAP_DP, CRYPTO_FOOTER_DP * (1f + larger), maxRows)
    return when {
      rows > 0 || !older || total <= 0 -> CryptoFit(rows)
      rowDp <= heightDp -> CryptoFit(1, more = false)
      PRICE_LINE_SP * (1f + larger) <= heightDp -> CryptoFit(1, more = false, priceOnly = true)
      else -> CryptoFit(0)
    }
  }
}
