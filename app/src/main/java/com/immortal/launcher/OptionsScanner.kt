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
    /**
     * What fits the band, perhaps nothing. Not [whole]: some of it could not be read, so there may be more.
     * [missing] are the symbols of which nothing is known now.
     */
    data class Hits(val hits: List<Hit>, val whole: Boolean = true, val missing: Set<String> = emptySet()) : Answer

    /** There are no keys, or Alpaca does not accept them. */
    data object Refused : Answer

    /** No usable answer for any symbol. */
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
    if (read.isEmpty()) return if (chains.any { it.second == OptionAnswer.Refused }) Answer.Refused else Answer.Failed
    val whole = read.size == chains.size && read.all { it.second.whole }
    val found = read.associate { (ticker, chain) -> ticker to filterChain(ticker, chain.contracts, isCall, deltaMin, deltaMax) }
    val known = read.filter { (ticker, chain) -> chain.whole || found.getValue(ticker).isNotEmpty() }.map { it.first }
    return Answer.Hits(nearest(found.values.flatten(), deltaMin, deltaMax, max), whole, chains.map { it.first }.toSet() - known.toSet())
  }

  /** The [max] of [hits] closest to the middle of the band, the closest first. */
  internal fun nearest(hits: List<Hit>, deltaMin: Double, deltaMax: Double, max: Int = 8): List<Hit> {
    val center = (deltaMin + deltaMax) / 2.0
    return hits.sortedBy { abs(abs(it.delta) - center) }.take(max)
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
 * [latest] is how the latest scan ended. A symbol it could not read keeps its rows; [olderAt] has their time.
 * Times are elapsed time (since boot), so a clock that is set changes nothing. In memory only. The rules are those of [HomeStockKeep].
 */
internal data class OptionsKeep(
    val hits: List<OptionsScanner.Hit>,
    val readAtMs: Long?,
    val latest: OptionsScanner.Answer,
    val olderAt: Map<String, Long> = emptyMap(),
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

  /** This without the rows that are too old to show, or null when all of it is. */
  fun current(nowMs: Long): OptionsKeep? {
    if (readAtMs != null && nowMs >= readAtMs + HomeStockKeep.KEEP_MS) return null
    val tooOld = olderAt.filterValues { nowMs >= it + HomeStockKeep.KEEP_MS }.keys
    if (tooOld.isEmpty()) return this
    val left = hits.filter { it.underlying !in tooOld }
    // Without rows it would say that nothing fits, but the symbols that are missing had some.
    return copy(hits = left, readAtMs = readAtMs.takeIf { left.isNotEmpty() }, olderAt = olderAt - tooOld)
  }

  /** Whether all of it needs its time. An empty result does too while a symbol is missing. */
  private fun older(readAtMs: Long, nowMs: Long): Boolean =
      latest == OptionsScanner.Answer.Failed || lacking && hits.isEmpty() || nowMs > readAtMs + REFRESH_MS + GRACE_MS

  /**
   * "As of 9:41 AM" when the refresh failed or is overdue; "As of 9:41 AM: AAPL" when only some of the first [maxRows]
   * rows are older; null while they are all from the latest refresh. Without [names], for a card too narrow for them,
   * the oldest time stands for all: "As of 9:41 AM" or "Some as of 9:41 AM".
   */
  fun timeText(
      elapsedMs: Long,
      wallMs: Long,
      use24: Boolean,
      maxRows: Int,
      zone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault(),
      names: Boolean = true,
  ): String? {
    if (readAtMs == null) return null
    fun text(atMs: Long) = pricesAsOf(wallMs - (elapsedMs - atMs), wallMs, use24, zone, locale)
    val all = older(readAtMs, elapsedMs)
    val symbols = hits.take(maxRows).map { it.underlying }.distinct()
    if (symbols.isEmpty()) return if (all) text(readAtMs) else null
    val old = symbols.filter { all || it in olderAt }
    if (old.isEmpty()) return null
    if (!names) return text(old.minOf { olderAt[it] ?: readAtMs }).let { if (all) it else "Some a" + it.drop(1) }
    val times = old.groupBy { text(olderAt[it] ?: readAtMs) }
    if (all && times.size == 1) return times.keys.single()
    return times.entries.joinToString(" · ") { (time, of) -> "$time: ${of.joinToString(", ")}" }
  }

  /** Time until the card must be drawn again: when the result becomes overdue, or a new day adds the weekday. */
  fun redrawInMs(elapsedMs: Long, wallMs: Long, zone: TimeZone = TimeZone.getDefault()): Long? = when {
    readAtMs == null -> null
    older(readAtMs, elapsedMs) -> olderPricesRedrawMs(wallMs, zone)
    else -> (readAtMs + REFRESH_MS + GRACE_MS + 1 - elapsedMs)
        .let { if (olderAt.isEmpty()) it else minOf(it, olderPricesRedrawMs(wallMs, zone)) }
  }

  /**
   * Time to the next scan after [misses] in a row without a full result. It ends when this result runs out. Every scan
   * reads all symbols, so when some answer, one that never does must not make them all be read more often than usual.
   */
  fun waitMs(misses: Int, nowMs: Long): Long {
    val usual = misses == 0 || latest == OptionsScanner.Answer.Refused ||
        latest is OptionsScanner.Answer.Hits && misses > QUICK_TRIES
    val pace = if (usual) REFRESH_MS else pricesRetryMs(misses)
    return if (readAtMs == null) pace else minOf(pace, readAtMs + HomeStockKeep.KEEP_MS - nowMs)
  }

  companion object {
    const val REFRESH_MS = 60L * 60 * 1000
    /** A scan reads several long lists; the time must not flash up for it. */
    private const val GRACE_MS = 2 * 60_000L

    /** After 1, 2, 5 and 15 minutes. */
    private const val QUICK_TRIES = 4

    /**
     * What to keep once a scan ended with [answer]: a failure leaves [previous] and its age alone, for all symbols or
     * for those that are missing. [pick] orders and cuts new and older rows together.
     */
    fun after(
        previous: OptionsKeep?,
        answer: OptionsScanner.Answer,
        nowMs: Long,
        pick: (List<OptionsScanner.Hit>) -> List<OptionsScanner.Hit> = { it },
    ): OptionsKeep = when (answer) {
      is OptionsScanner.Answer.Hits -> merged(previous?.current(nowMs), answer, nowMs, pick)
      OptionsScanner.Answer.Refused -> OptionsKeep(emptyList(), null, answer)
      OptionsScanner.Answer.Failed -> previous?.current(nowMs)?.takeIf { it.readAtMs != null }?.copy(latest = answer)
          ?: OptionsKeep(emptyList(), null, answer)
    }

    private fun merged(
        previous: OptionsKeep?,
        answer: OptionsScanner.Answer.Hits,
        nowMs: Long,
        pick: (List<OptionsScanner.Hit>) -> List<OptionsScanner.Hit>,
    ): OptionsKeep {
      val readAtMs = previous?.readAtMs
      val old = previous?.hits.orEmpty().filter { it.underlying in answer.missing }
      val hits = if (old.isEmpty()) answer.hits else pick(answer.hits + old)
      // Nothing to show, but not everything was read. "Nothing fits" is only known from a time when that was so.
      if (hits.isEmpty() && !answer.whole) return OptionsKeep(emptyList(), readAtMs.takeIf { previous?.hits.isNullOrEmpty() }, answer)
      val before = previous?.olderAt.orEmpty()
      val olderAt = old.associate { it.underlying to (before[it.underlying] ?: readAtMs ?: nowMs) }
      return OptionsKeep(hits, nowMs, answer, olderAt)
    }

    /** Scans in a row without a full result with rows, [before] this [answer]. */
    fun misses(before: Int, answer: OptionsScanner.Answer): Int =
        if (answer is OptionsScanner.Answer.Hits && answer.whole && answer.hits.isNotEmpty()) 0 else before + 1
  }
}
