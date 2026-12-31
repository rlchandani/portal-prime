/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import com.immortal.launcher.AlpacaClient.StockAnswer
import com.immortal.launcher.AlpacaClient.StockQuote
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The last good stock prices ([quotes]) and when they were read. [failed] is true when the latest request failed.
 * [symbols] are the ones last asked for. Times are elapsed time (since boot), so a clock that is set or jumps changes
 * nothing. In memory only, and without the keys.
 */
internal data class HomeStockKeep(
    val symbols: List<String>,
    val quotes: List<StockQuote> = emptyList(),
    val readAtMs: Long = 0L,
    val failed: Boolean = false,
) {
  /** Prices of [tickers] in their order, so a removed one is gone at once. Null while a new list is still unread. */
  fun shown(tickers: List<String>): List<StockQuote>? {
    val rows = tickers.mapNotNull { ticker -> quotes.firstOrNull { it.symbol == ticker } }
    return rows.takeIf { it.isNotEmpty() || symbols == tickers }
  }

  /** This, or null once its prices are too old to show. */
  fun current(nowMs: Long): HomeStockKeep? = takeIf { quotes.isEmpty() || nowMs < readAtMs + KEEP_MS }

  /**
   * Whether the prices need their time: their refresh failed, or is overdue because Home was not in front. Told from
   * the clock, so it is right in the first picture after a return, before any request.
   */
  private fun older(nowMs: Long): Boolean =
      quotes.isNotEmpty() && (failed || nowMs > readAtMs + REFRESH_MS + GRACE_MS)

  /** "As of 9:41 AM", with the weekday when that was not today; null while the prices are from the latest refresh. */
  fun timeText(
      elapsedMs: Long,
      wallMs: Long,
      use24: Boolean,
      zone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault(),
  ): String? {
    if (!older(elapsedMs)) return null
    return pricesAsOf(wallMs - (elapsedMs - readAtMs), wallMs, use24, zone, locale)
  }

  /** Time until the card must be drawn again: when the prices become overdue, or a new day adds the weekday. */
  fun redrawInMs(elapsedMs: Long, wallMs: Long, zone: TimeZone = TimeZone.getDefault()): Long? {
    if (quotes.isEmpty()) return null
    if (!older(elapsedMs)) return readAtMs + REFRESH_MS + GRACE_MS + 1 - elapsedMs
    return olderPricesRedrawMs(wallMs, zone)
  }

  companion object {
    /**
     * Four days. The last price of a Friday stays the last one until Monday, or Tuesday after a holiday, so a shorter
     * limit would empty the card over a weekend. It is also well under a week, so the weekday names one day only.
     */
    const val KEEP_MS = 4L * 24 * 60 * 60 * 1000
    const val REFRESH_MS = 30L * 60 * 1000
    /** An ordinary refresh takes a moment; the time must not flash up for it. */
    private const val GRACE_MS = 60_000L

    /**
     * What to keep once a request for [symbols] ended with [answer]. An answer replaces everything, even when it has no
     * prices; refused keys leave nothing; a failure leaves [previous] and its age alone.
     */
    fun after(previous: HomeStockKeep?, answer: StockAnswer, symbols: List<String>, nowMs: Long): HomeStockKeep =
        when (answer) {
          is StockAnswer.Quotes -> HomeStockKeep(symbols, answer.quotes, nowMs)
          StockAnswer.Refused -> HomeStockKeep(symbols)
          StockAnswer.Failed ->
              previous?.takeIf { it.quotes.isNotEmpty() && nowMs < it.readAtMs + KEEP_MS }
                  ?.copy(symbols = symbols, failed = true) ?: HomeStockKeep(symbols, failed = true)
        }

    /** Requests in a row without prices, [before] this [answer]. */
    fun misses(before: Int, answer: StockAnswer): Int =
        if (answer is StockAnswer.Quotes && answer.quotes.isNotEmpty()) 0 else before + 1

    /**
     * Time to the next request: slower with every one of [misses], and at once slow for refused keys, which only an
     * edit can put right. It follows the [answer], not what is shown, and ends when [kept] runs out.
     */
    fun waitMs(answer: StockAnswer, misses: Int, kept: HomeStockKeep, nowMs: Long): Long {
      val pace =
          if (misses == 0 || answer is StockAnswer.Refused) REFRESH_MS
          else pricesRetryMs(misses)
      return if (kept.quotes.isEmpty()) pace else minOf(pace, kept.readAtMs + KEEP_MS - nowMs)
    }
  }
}

private val RETRY_MINUTES = listOf(1L, 2L, 5L, 15L, 30L)

/** Time to the next request after [misses] (1 or more) in a row without prices: slower with every one. */
internal fun pricesRetryMs(misses: Int): Long =
    RETRY_MINUTES[misses.coerceIn(1, RETRY_MINUTES.size) - 1] * 60_000L

/** The longest time between two drawings of older prices, so a clock that was set is noticed. */
internal const val PRICES_REDRAW_MS = 15L * 60 * 1000
/** From here on a weekday could mean two days, so the date is named. */
private const val WEEKDAY_NAMES_ONE_DAY_MS = 6L * 24 * 60 * 60 * 1000

/**
 * "As of 9:41 AM" for prices read at [readWallMs]: with the weekday when that was not today, and with the date when it
 * is about a week ago or more. The one wording of the Stocks and Crypto cards.
 */
internal fun pricesAsOf(readWallMs: Long, wallMs: Long, use24: Boolean, zone: TimeZone, locale: Locale): String =
    "As of " + readTime(readWallMs, wallMs, use24, zone, locale)

/** The time alone, as in [pricesAsOf]; also for the News card. */
internal fun readTime(readWallMs: Long, wallMs: Long, use24: Boolean, zone: TimeZone, locale: Locale): String {
  val clock = if (use24) "HH:mm" else "h:mm a"
  val pattern = when {
    dayOf(readWallMs, zone) == dayOf(wallMs, zone) -> clock
    wallMs - readWallMs < WEEKDAY_NAMES_ONE_DAY_MS -> "EEE $clock"
    else -> "MMM d, $clock"
  }
  return SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(Date(readWallMs))
}

/** Time until older prices must be drawn again: when a new day changes the wording, or sooner. */
internal fun olderPricesRedrawMs(wallMs: Long, zone: TimeZone): Long {
  val midnight = Calendar.getInstance(zone).run {
    timeInMillis = wallMs
    add(Calendar.DAY_OF_YEAR, 1)
    listOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND).forEach { set(it, 0) }
    timeInMillis
  }
  return (midnight - wallMs).coerceIn(1L, PRICES_REDRAW_MS)
}

private fun dayOf(ms: Long, zone: TimeZone): Pair<Int, Int> =
    Calendar.getInstance(zone).run {
      timeInMillis = ms
      get(Calendar.YEAR) to get(Calendar.DAY_OF_YEAR)
    }

/** Keeps this state up to date with the prices of [symbols] from [load] until cancelled; [misses] outlives a pause. */
internal suspend fun MutableState<HomeStockKeep?>.keepStockPrices(
    symbols: List<String>,
    misses: MutableIntState,
    nowMs: () -> Long,
    wait: suspend (Long) -> Unit,
    load: suspend () -> StockAnswer,
) {
  while (true) {
    value = value?.current(nowMs())
    val answer = load()
    val now = nowMs()
    val kept = HomeStockKeep.after(value, answer, symbols, now)
    value = kept
    misses.intValue = HomeStockKeep.misses(misses.intValue, answer)
    wait(HomeStockKeep.waitMs(answer, misses.intValue, kept, now))
  }
}

/** Returns once the network is back after it was seen gone. [offline] remembers that over a pause. */
internal suspend fun awaitNetworkReturn(
    offline: MutableState<Boolean>,
    online: suspend () -> Boolean,
    wait: suspend (Long) -> Unit,
) {
  while (true) {
    val connected = online()
    val returned = connected && offline.value
    offline.value = !connected
    if (returned) return
    wait(HomeConnectivity.RECHECK_MS)
  }
}
