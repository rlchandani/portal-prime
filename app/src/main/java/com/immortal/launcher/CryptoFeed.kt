/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import org.json.JSONArray

/**
 * Keyless crypto prices from CoinGecko's public `coins/markets` endpoint (no API key). One GET
 * returns price, 24h change AND a 7-day sparkline per coin — the sparkline feeds the widget's
 * mini price chart (Dusk Aurora design).
 *
 * Response shape (array, one object per coin):
 * ```
 * [ { "id": "bitcoin", "symbol": "btc", "current_price": 43000.0,
 *     "price_change_percentage_24h": 2.34,
 *     "sparkline_in_7d": { "price": [42800.1, 42910.5, …] } }, … ]
 * ```
 *
 * Results are cached via [HttpCache] so the widget renders instantly and survives CoinGecko's
 * rate limits (the free tier throttles hard) or brief offline periods by serving the last value.
 */
object CryptoFeed {

  private const val BASE = "https://api.coingecko.com/api/v3/coins/markets"
  private const val CACHE_KEY = "crypto_markets"
  // Fresh window for the cache — CoinGecko's free tier is rate-limited, and prices at a glance
  // don't need sub-5-minute precision on a wall display.
  internal const val TTL_MS = 5L * 60 * 1000
  // Downsample the ~168-point 7d sparkline to this many points — plenty for a 50dp-wide chart.
  private const val SPARK_POINTS = 24

  /** A coin: symbol, USD price (NaN when there is none), 24h % change, and a downsampled 7d sparkline (may be empty). */
  data class Quote(
      val id: String,
      val symbol: String,
      val usd: Double,
      val change24h: Double?,
      val spark: List<Double> = emptyList(),
  )

  /** The markets request for [ids] (comma-separated CoinGecko ids). */
  internal fun url(ids: String): String = "$BASE?vs_currency=usd&ids=$ids&sparkline=true&price_change_percentage=24h"

  /**
   * Fetch quotes for [coins], preserving their order. Blocking — call from a background dispatcher.
   * Failed requests or malformed responses serve cached (possibly stale) prices when available; with
   * nothing cached the result is [CryptoLoad.Failed]. A valid empty markets array replaces old prices.
   * Coins the API doesn't return are dropped. The result says when its prices were read, and whether a request was made
   * now and failed; saved prices still inside their time need no request and are no failure.
   */
  internal fun load(context: Context, coins: List<CryptoConfig.Coin>): CryptoLoad {
    if (coins.isEmpty()) return CryptoLoad.Loaded(emptyList())
    val ids = coins.joinToString(",") { it.id }
    val url = url(ids)
    val key = "$CACHE_KEY:$ids"
    val nowMs = System.currentTimeMillis()
    val savedAtMs = HttpCache.updatedAt(context, key)
    // After the clock was set back, saved prices would count as just read until it catches up.
    val ttlMs = if (savedAtMs != null && savedAtMs > nowMs) 0L else TTL_MS
    var asked = false
    var answered = false
    val body =
        HttpCache.getOrFetch(context, key, ttlMs, nowMs) {
          asked = true
          // Admit the response before publication so an error page cannot replace usable prices.
          Http.getString(url)?.takeIf { decode(it, coins) != null }?.also { answered = true }
        }
    return CryptoLoad.from(body, coins, atMs = if (answered) nowMs else savedAtMs, failed = asked && !answered)
  }

  /** [load]'s quotes; a failure reads as no quotes. */
  fun fetch(context: Context, coins: List<CryptoConfig.Coin>): List<Quote> = load(context, coins).quotes

  /** Parse the markets array into [Quote]s ordered like [coins], skipping coins the API omitted. */
  internal fun parse(body: String, coins: List<CryptoConfig.Coin>): List<Quote> =
      decode(body, coins).orEmpty()

  /** Null distinguishes failed decoding from a valid response with no configured coins. */
  private fun decode(body: String, coins: List<CryptoConfig.Coin>): List<Quote>? =
      runCatching {
            val arr = JSONArray(body)
            val byId = HashMap<String, Quote>(arr.length())
            for (i in 0 until arr.length()) {
              val o = arr.optJSONObject(i) ?: continue
              val id = o.optString("id") ?: continue
              val change = o.optDouble("price_change_percentage_24h")
              val sparkArr = o.optJSONObject("sparkline_in_7d")?.optJSONArray("price")
              byId[id] =
                  Quote(
                      id = id,
                      symbol = o.optString("symbol").uppercase(),
                      usd = o.optDouble("current_price", Double.NaN),
                      change24h = change.takeIf { it.isFinite() },
                      spark = downsample(sparkArr),
                  )
            }
            coins.mapNotNull { coin ->
              // Keep the user's configured symbol label (byId's is API-derived).
              // A learned coin (blank symbol, Jarvis personalization) shows CoinGecko's own.
              byId[coin.id]?.let { if (coin.symbol.isBlank()) it else it.copy(symbol = coin.symbol) }
            }
          }
          .getOrNull()

  /** Evenly downsample a JSON price array to [SPARK_POINTS] doubles (empty when absent/short); gaps are left out. */
  private fun downsample(arr: JSONArray?): List<Double> {
    val prices = (0 until (arr?.length() ?: 0)).mapNotNull { i -> arr?.optDouble(i, Double.NaN)?.takeIf { it.isFinite() } }
    if (prices.size < 2) return emptyList()
    val count = minOf(SPARK_POINTS, prices.size)
    return (0 until count).map { i -> prices[i * (prices.size - 1) / (count - 1)] }
  }
}
