/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.AlpacaClient.OptionAnswer
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * The options-scanner engine: fetches option chains for the configured underlyings via
 * [AlpacaClient], filters to contracts whose (Alpaca-computed) delta falls in the user's band, and
 * decodes the OCC contract symbol for display. No Black-Scholes here — Alpaca returns `greeks.delta`
 * server-side, so this is a pure filter + presentation layer.
 *
 * OCC symbol format (21 chars): `ROOT`(≤6, left) + `YYMMDD` + `C|P` + `strike*1000`(8 digits).
 * e.g. `AAPL  241220C00300000` → AAPL, 2024-12-20, Call, strike 300.00.
 */
object OptionsScanner {

  /** A scanner result row: the underlying, expiry, type, strike, delta, IV, and a mid/last price. */
  data class Hit(
      val underlying: String,
      val expiry: String, // yyyy-MM-dd
      val call: Boolean,
      val strike: Double,
      val delta: Double,
      val impliedVolatility: Double?,
      val mid: Double?,
  )

  /** How a scan ended. */
  internal sealed interface Answer {
    /** What fits the band, perhaps nothing. Not [whole]: some of it could not be read, so there may be more. */
    data class Hits(val hits: List<Hit>, val whole: Boolean = true) : Answer

    /** There are no keys, or Alpaca does not accept them. */
    data object Refused : Answer

    /** No usable answer, or nothing that fits in the part that could be read. */
    data object Failed : Answer
  }

  /**
   * Scan all [tickers] and return contracts in the [deltaMin]..[deltaMax] band, sorted so contracts
   * closest to the band's center appear first, capped at [max]. Blocking — call off the main thread.
   * Delta is compared by magnitude, so a puts scan (negative deltas) matches a positive band too.
   * [checkCancelled] runs outside best-effort fetching/parsing before and after each ticker.
   */
  internal fun scan(
      context: Context,
      tickers: List<String>,
      type: String,
      deltaMin: Double,
      deltaMax: Double,
      expiryDays: Int,
      max: Int = 8,
      now: Long = System.currentTimeMillis(),
      checkCancelled: () -> Unit = {},
  ): Answer {
    checkCancelled()
    if (tickers.isEmpty()) return Answer.Hits(emptyList())
    if (!AlpacaConfig.isConfigured(context)) {
      checkCancelled()
      return Answer.Refused
    }
    val (gte, lte) = expiryWindow(now, expiryDays)
    val isCall = type != OptionsScanConfig.TYPE_PUT
    val chains = tickers.map { ticker ->
      checkCancelled()
      val answer = AlpacaClient.fetchOptionChain(context, ticker, type, gte, lte,
          checkCancelled = checkCancelled)
      checkCancelled()
      ticker to answer
    }
    val result = answerOf(chains, isCall, deltaMin, deltaMax, max)
    checkCancelled()
    return result
  }

  /** Pure: what the answers for all tickers come to. Those that answered count, whatever became of the others. */
  internal fun answerOf(
      chains: List<Pair<String, OptionAnswer>>,
      isCall: Boolean,
      deltaMin: Double,
      deltaMax: Double,
      max: Int = 8,
  ): Answer {
    val read = chains.mapNotNull { (ticker, answer) -> (answer as? OptionAnswer.Contracts)?.let { ticker to it } }
    if (read.isEmpty() && chains.any { it.second == OptionAnswer.Refused }) return Answer.Refused
    val whole = read.size == chains.size && read.all { it.second.whole }
    val center = (deltaMin + deltaMax) / 2.0
    val hits = read.flatMap { (ticker, chain) -> filterChain(ticker, chain.contracts, isCall, deltaMin, deltaMax) }
        .sortedBy { abs(abs(it.delta) - center) }.take(max)
    return if (hits.isEmpty() && !whole) Answer.Failed else Answer.Hits(hits, whole)
  }

  /** Today and today+[days] as ISO yyyy-MM-dd strings (UTC), for the expiry_date_gte/lte params. */
  internal fun expiryWindow(now: Long, days: Int): Pair<String, String> {
    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    val gte = fmt.format(java.util.Date(now))
    val lte = fmt.format(java.util.Date(now + days.coerceIn(1, 365) * 24L * 60 * 60 * 1000))
    return gte to lte
  }

  /**
   * Pure: keep contracts whose delta magnitude is within [deltaMin]..[deltaMax], decoding each OCC
   * symbol. Contracts without a delta (Alpaca omits greeks for unpriced contracts) are dropped —
   * they can't be band-filtered. Compared by magnitude so put deltas (negative) match a positive band.
   */
  internal fun filterChain(
      underlying: String,
      chain: List<AlpacaClient.OptionContract>,
      isCall: Boolean,
      deltaMin: Double,
      deltaMax: Double,
  ): List<Hit> {
    val lo = minOf(deltaMin, deltaMax)
    val hi = maxOf(deltaMin, deltaMax)
    return chain.mapNotNull { c ->
      val d = c.delta ?: return@mapNotNull null
      val mag = abs(d)
      if (mag < lo || mag > hi) return@mapNotNull null
      val occ = parseOcc(c.symbol) ?: return@mapNotNull null
      val mid = midPrice(c)
      Hit(
          underlying = underlying,
          expiry = occ.expiry,
          call = occ.call,
          strike = occ.strike,
          delta = d,
          impliedVolatility = c.impliedVolatility,
          mid = mid,
      )
    }
  }

  /** Mid of bid/ask when both present, else last, else whichever side exists. */
  private fun midPrice(c: AlpacaClient.OptionContract): Double? {
    val b = c.bid
    val a = c.ask
    return when {
      b != null && a != null && (b > 0 || a > 0) -> (b + a) / 2.0
      c.last != null -> c.last
      a != null -> a
      b != null -> b
      else -> null
    }
  }

  private data class Occ(val root: String, val expiry: String, val call: Boolean, val strike: Double)

  /**
   * Decode an OCC option symbol. The last 15 characters are fixed-width (`YYMMDD` + `C|P` + 8-digit
   * strike×1000); the root is everything before that. Returns null if it doesn't match the shape.
   */
  private fun parseOcc(symbol: String): Occ? {
    val s = symbol.trim()
    if (s.length < 15) return null
    val tail = s.substring(s.length - 15)
    val root = s.substring(0, s.length - 15).trim()
    return runCatching {
          val yy = tail.substring(0, 2).toInt()
          val mm = tail.substring(2, 4).toInt()
          val dd = tail.substring(4, 6).toInt()
          val cp = tail[6]
          val strikeRaw = tail.substring(7).toLong()
          if (cp != 'C' && cp != 'P') return null
          Occ(
              root = root,
              expiry = "20%02d-%02d-%02d".format(yy, mm, dd),
              call = cp == 'C',
              strike = strikeRaw / 1000.0,
          )
        }
        .getOrNull()
  }
}

/**
 * The Options card's last good result ([hits]) and when it was read ([readAtMs], null when there never was one).
 * [latest] is how the latest scan ended. Times are elapsed time (since boot), so a clock that is set changes nothing.
 * In memory only. The rules are those of [HomeStockKeep].
 */
internal data class OptionsKeep(
    val hits: List<OptionsScanner.Hit>,
    val readAtMs: Long?,
    val latest: OptionsScanner.Answer,
) {
  /** Whether something could not be read, so that a network that comes back is worth another try. */
  val lacking: Boolean
    get() = latest == OptionsScanner.Answer.Failed || (latest as? OptionsScanner.Answer.Hits)?.whole == false

  /** What the card says instead of rows. */
  val words: String
    get() = when {
      latest == OptionsScanner.Answer.Refused -> "No quotes" // as Stocks
      readAtMs == null -> "Couldn't load"
      else -> "No contracts in band"
    }

  /** This, or null once its result is too old to show. */
  fun current(nowMs: Long): OptionsKeep? = takeIf { readAtMs == null || nowMs < readAtMs + HomeStockKeep.KEEP_MS }

  private fun older(readAtMs: Long, nowMs: Long): Boolean =
      latest == OptionsScanner.Answer.Failed || nowMs > readAtMs + REFRESH_MS + GRACE_MS

  /** "As of 9:41 AM" when the refresh failed or is overdue; null while the result is from the latest one. */
  fun timeText(
      elapsedMs: Long,
      wallMs: Long,
      use24: Boolean,
      zone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault(),
  ): String? {
    if (readAtMs == null || !older(readAtMs, elapsedMs)) return null
    return pricesAsOf(wallMs - (elapsedMs - readAtMs), wallMs, use24, zone, locale)
  }

  /** Time until the card must be drawn again: when the result becomes overdue, or a new day adds the weekday. */
  fun redrawInMs(elapsedMs: Long, wallMs: Long, zone: TimeZone = TimeZone.getDefault()): Long? = when {
    readAtMs == null -> null
    older(readAtMs, elapsedMs) -> olderPricesRedrawMs(wallMs, zone)
    else -> readAtMs + REFRESH_MS + GRACE_MS + 1 - elapsedMs
  }

  /** Time to the next scan after [misses] in a row without a full result. It ends when this result runs out. */
  fun waitMs(misses: Int, nowMs: Long): Long {
    val pace = if (misses == 0 || latest == OptionsScanner.Answer.Refused) REFRESH_MS else pricesRetryMs(misses)
    return if (readAtMs == null) pace else minOf(pace, readAtMs + HomeStockKeep.KEEP_MS - nowMs)
  }

  companion object {
    const val REFRESH_MS = 60L * 60 * 1000
    /** A scan reads several long lists; the time must not flash up for it. */
    private const val GRACE_MS = 2 * 60_000L

    /** What to keep once a scan ended with [answer]: only a failure leaves [previous] and its age alone. */
    fun after(previous: OptionsKeep?, answer: OptionsScanner.Answer, nowMs: Long): OptionsKeep = when (answer) {
      is OptionsScanner.Answer.Hits -> OptionsKeep(answer.hits, nowMs, answer)
      OptionsScanner.Answer.Refused -> OptionsKeep(emptyList(), null, answer)
      OptionsScanner.Answer.Failed -> previous?.current(nowMs)?.takeIf { it.readAtMs != null }?.copy(latest = answer)
          ?: OptionsKeep(emptyList(), null, answer)
    }

    /** Scans in a row without a full result with rows, [before] this [answer]. */
    fun misses(before: Int, answer: OptionsScanner.Answer): Int =
        if (answer is OptionsScanner.Answer.Hits && answer.whole && answer.hits.isNotEmpty()) 0 else before + 1
  }
}
