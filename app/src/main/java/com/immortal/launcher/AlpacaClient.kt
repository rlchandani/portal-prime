/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.net.URLEncoder
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import org.json.JSONException
import org.json.JSONObject

/**
 * Thin client over the Alpaca Market Data API, shared by the stocks quote widget and the options
 * scanner. Handles auth ([AlpacaConfig.authHeaders]) and JSON fetching via the shared [Http] helper;
 * parsing lives in typed methods here so callers get plain data classes.
 *
 * Isolated behind this object because the options endpoint is a `v1beta1` beta namespace whose shape
 * could change — keeping the URL/parse in one place limits the churn if it does.
 *
 * Endpoints used:
 *  - Stocks:  `GET /v2/stocks/snapshots?symbols=…&feed=iex`
 *  - Options: `GET /v1beta1/options/snapshots/{underlying}?feed=indicative&type=…&expiration_date_*=…`
 */
object AlpacaClient {

  private const val TAG = "AlpacaClient"

  /** The US exchanges' zone: a trading day is a day there. */
  private val MARKET_ZONE: ZoneId = ZoneId.of("America/New_York")

  /**
   * A stock quote for the widget: symbol, last price, and daily change (absolute + percent). [day] is the trading day
   * that change belongs to; null when Alpaca doesn't say, or when the price is newer than the day it is compared with.
   */
  data class StockQuote(
      val symbol: String,
      val last: Double,
      val change: Double,
      val changePct: Double,
      val day: LocalDate? = null,
  )

  /**
   * A single option contract from a snapshot: the OCC contract symbol, its Black-Scholes delta and
   * implied volatility (server-computed by Alpaca; nullable per contract), and quote/last prices.
   */
  data class OptionContract(
      val symbol: String,
      val delta: Double?,
      val impliedVolatility: Double?,
      val bid: Double?,
      val ask: Double?,
      val last: Double?,
  )

  // --- stocks -----------------------------------------------------------------

  /** How a request for stock prices ended, for a caller that keeps earlier prices. */
  internal sealed interface StockAnswer {
    /** Alpaca answered. Symbols it has no price for are left out, so [quotes] may be empty. */
    data class Quotes(val quotes: List<StockQuote>) : StockAnswer

    /** There are no keys, or Alpaca does not accept them. */
    data object Refused : StockAnswer

    /** No usable answer: offline, too slow, a server error or something that is not Alpaca's JSON. */
    data object Failed : StockAnswer
  }

  /**
   * Fetch snapshots for [symbols] and reduce to display quotes. Daily change is computed as
   * `dailyBar.c - prevDailyBar.c` (Alpaca has no change field). Blocking — call off the main thread.
   * Returns an empty list if unconfigured or on failure; symbols the API omits are dropped.
   */
  fun fetchStockQuotes(context: Context, symbols: List<String>): List<StockQuote> =
      (readStockQuotes(context, symbols) as? StockAnswer.Quotes)?.quotes.orEmpty()

  /** [fetchStockQuotes], but tells a failure and refused keys from an answer without prices. Blocking. */
  internal fun readStockQuotes(context: Context, symbols: List<String>): StockAnswer {
    val list = symbols.joinToString(",") { it.trim().uppercase() }.trim(',')
    if (list.isBlank()) return StockAnswer.Quotes(emptyList())
    val headers = AlpacaConfig.authHeaders(context)
    if (headers.isEmpty()) return StockAnswer.Refused
    val url = "${AlpacaConfig.DATA_HOST}/v2/stocks/snapshots?symbols=$list&feed=${AlpacaConfig.FEED}"
    return stockAnswer(Http.getForOutcome(url, headers), symbols)
  }

  /** Pure reading of the stocks/snapshots [reply]. */
  internal fun stockAnswer(reply: Http.Outcome<String>, symbols: List<String>): StockAnswer {
    if (reply.code == HTTP_UNAUTHORIZED || reply.code == HTTP_FORBIDDEN) return StockAnswer.Refused
    val body = reply.value ?: return StockAnswer.Failed
    return try {
      StockAnswer.Quotes(parseStockQuotes(body, symbols))
    } catch (e: JSONException) {
      // The message quotes the body, which may be some login page's: only the kind of error is logged.
      Log.w(TAG, "stock prices could not be read: ${e.javaClass.simpleName}")
      StockAnswer.Failed
    }
  }

  /** Pure parse of the stocks/snapshots response into ordered [StockQuote]s. Throws [JSONException] if it is not JSON. */
  internal fun parseStockQuotes(body: String, symbols: List<String>): List<StockQuote> {
    val json = JSONObject(body)
    return symbols.mapNotNull { raw ->
      val sym = raw.trim().uppercase()
      val snap = json.optJSONObject(sym) ?: return@mapNotNull null
      val last =
          snap.optJSONObject("latestTrade")?.optDouble("p")?.takeUnless { it.isNaN() }
              ?: snap.optJSONObject("dailyBar")?.optDouble("c")
              ?: return@mapNotNull null
      if (last.isNaN()) return@mapNotNull null
      val prevClose = snap.optJSONObject("prevDailyBar")?.optDouble("c")
      val change = if (prevClose != null && !prevClose.isNaN() && prevClose != 0.0) last - prevClose else 0.0
      val pct = if (prevClose != null && !prevClose.isNaN() && prevClose != 0.0) change / prevClose * 100.0 else 0.0
      StockQuote(sym, last, change, pct, tradingDay(snap))
    }
  }

  /**
   * The day of the last trade, or of the daily bar without one. Before the opening the last trade can be today's while
   * the bars are still those of the last two trading days: the change then spans more than one day and has none.
   */
  private fun tradingDay(snap: JSONObject): LocalDate? {
    val bar = marketDay(snap.optJSONObject("dailyBar"))
    val trade = snap.optJSONObject("latestTrade")?.takeUnless { it.optDouble("p").isNaN() } ?: return bar
    return marketDay(trade)?.takeIf { bar == null || bar == it }
  }

  /** The New York day of [entry]'s time `t` ("2026-11-20T20:59:59.12Z"). */
  private fun marketDay(entry: JSONObject?): LocalDate? = runCatching {
    OffsetDateTime.parse(entry?.optString("t").orEmpty()).atZoneSameInstant(MARKET_ZONE).toLocalDate()
  }.getOrNull()

  // --- options ----------------------------------------------------------------

  /** How a request for an option chain ended, for a caller that keeps an earlier result. */
  internal sealed interface OptionAnswer {
    /** Alpaca answered, perhaps with nothing. Not [whole]: a later page failed, so there may be more. */
    data class Contracts(val contracts: List<OptionContract>, val whole: Boolean = true) : OptionAnswer

    /** There are no keys, or Alpaca does not accept them. */
    data object Refused : OptionAnswer

    /** No usable answer: offline, too slow, a server error or something that is not Alpaca's JSON. */
    data object Failed : OptionAnswer
  }

  /**
   * Fetch the option-chain snapshot for [underlying], narrowed server-side to [contractType]
   * ("call"/"put") within the expiry window [expiryGte]..[expiryLte] (ISO yyyy-MM-dd). Follows
   * `next_page_token` up to [maxPages] pages. Returns every contract (delta filtering is the
   * caller's job). Blocking.
   */
  internal fun fetchOptionChain(
      context: Context,
      underlying: String,
      contractType: String,
      expiryGte: String,
      expiryLte: String,
      maxPages: Int = 5,
      checkCancelled: () -> Unit = {},
  ): OptionAnswer {
    checkCancelled()
    val sym = underlying.trim().uppercase()
    if (sym.isBlank()) return OptionAnswer.Contracts(emptyList())
    val headers = AlpacaConfig.authHeaders(context)
    if (headers.isEmpty()) {
      checkCancelled()
      return OptionAnswer.Refused
    }
    val out = ArrayList<OptionContract>()
    var pageToken: String? = null
    var page = 0
    do {
      checkCancelled()
      val url = buildString {
        append("${AlpacaConfig.DATA_HOST}/v1beta1/options/snapshots/$sym")
        append("?feed=${AlpacaConfig.OPTIONS_FEED}")
        append("&type=$contractType")
        append("&expiration_date_gte=$expiryGte")
        append("&expiration_date_lte=$expiryLte")
        append("&limit=1000")
        pageToken?.let { append("&page_token=${URLEncoder.encode(it, "UTF-8")}") }
      }
      val reply = Http.getForOutcome(url, headers)
      checkCancelled()
      val read = optionPage(reply)
      if (read.answer !is OptionAnswer.Contracts) {
        return if (page == 0) read.answer else OptionAnswer.Contracts(out, whole = false)
      }
      out.addAll(read.answer.contracts)
      pageToken = read.next
      page++
    } while (!pageToken.isNullOrBlank() && page < maxPages)
    checkCancelled()
    return OptionAnswer.Contracts(out)
  }

  /** One page of a chain, and the token of the [next] one if there is more. */
  internal data class OptionPage(val answer: OptionAnswer, val next: String? = null)

  /** Pure reading of one options/snapshots [reply]. */
  internal fun optionPage(reply: Http.Outcome<String>): OptionPage {
    if (reply.code == HTTP_UNAUTHORIZED || reply.code == HTTP_FORBIDDEN) return OptionPage(OptionAnswer.Refused)
    val body = reply.value ?: return OptionPage(OptionAnswer.Failed)
    return try {
      val (contracts, next) = parseOptionChain(body)
      OptionPage(OptionAnswer.Contracts(contracts), next)
    } catch (e: JSONException) {
      // The message quotes the body, which may be some login page's: only the kind of error is logged.
      Log.w(TAG, "options could not be read: ${e.javaClass.simpleName}")
      OptionPage(OptionAnswer.Failed)
    }
  }

  /**
   * Pure parse of an options snapshot response. Returns the contracts plus the `next_page_token`
   * (null when there are no more pages). Greeks/IV are nullable per contract (Alpaca omits them for
   * contracts without priced quotes), so they flow through as null rather than dropping the contract.
   * Throws [JSONException] if it is not JSON.
   */
  internal fun parseOptionChain(body: String): Pair<List<OptionContract>, String?> {
    val json = JSONObject(body)
    val snapshots = json.optJSONObject("snapshots") ?: return emptyList<OptionContract>() to null
    val contracts =
        snapshots.keys().asSequence().mapNotNull { key ->
          val snap = snapshots.optJSONObject(key) ?: return@mapNotNull null
          val greeks = snap.optJSONObject("greeks")
          val quote = snap.optJSONObject("latestQuote")
          OptionContract(
              symbol = key,
              delta = greeks?.optDouble("delta")?.takeUnless { it.isNaN() },
              impliedVolatility = snap.optDouble("impliedVolatility").takeUnless { it.isNaN() },
              bid = quote?.optDouble("bp")?.takeUnless { it.isNaN() },
              ask = quote?.optDouble("ap")?.takeUnless { it.isNaN() },
              last = snap.optJSONObject("latestTrade")?.optDouble("p")?.takeUnless { it.isNaN() },
          )
        }.toList()
    return contracts to json.optString("next_page_token", "").takeIf { it.isNotBlank() }
  }
}
