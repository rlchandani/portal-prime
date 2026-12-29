/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.MutableState
import com.immortal.launcher.AlpacaClient.StockAnswer
import com.immortal.launcher.AlpacaClient.StockQuote
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The last good stock prices ([quotes]) and when they were read. [checkedAtMs] is null while they come from the latest
 * refresh; otherwise it is the last time they were found to be older, and the card must show their time ([timeText]).
 * [symbols] are the ones last asked for. Times are elapsed time (since boot), so a clock that is set or jumps changes
 * nothing. In memory only, and without the keys.
 */
internal data class HomeStockKeep(
    val symbols: List<String>,
    val quotes: List<StockQuote> = emptyList(),
    val readAtMs: Long = 0L,
    val checkedAtMs: Long? = null,
) {
  /** Prices of [tickers] in their order, so a removed one is gone at once. Null while a new list is still unread. */
  fun shown(tickers: List<String>): List<StockQuote>? {
    val rows = tickers.mapNotNull { ticker -> quotes.firstOrNull { it.symbol == ticker } }
    return rows.takeIf { it.isNotEmpty() || symbols == tickers }
  }

  /**
   * What may stay up while a request is out: null once too old. Prices whose refresh is overdue (Home was not in front)
   * get their time already here, because the request can take a while.
   */
  fun beforeRequest(nowMs: Long): HomeStockKeep? = when {
    quotes.isEmpty() -> this
    nowMs >= readAtMs + KEEP_MS -> null
    checkedAtMs != null || nowMs > readAtMs + REFRESH_MS + RETRY_MS -> copy(checkedAtMs = nowMs)
    else -> this
  }

  /** "As of 9:41 AM", with the weekday when that was not today; null while the prices are from the latest refresh. */
  fun timeText(
      elapsedMs: Long,
      wallMs: Long,
      use24: Boolean,
      zone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault(),
  ): String? {
    if (checkedAtMs == null) return null
    val readWallMs = wallMs - (elapsedMs - readAtMs)
    val clock = if (use24) "HH:mm" else "h:mm a"
    val pattern = if (dayOf(readWallMs, zone) == dayOf(wallMs, zone)) clock else "EEE $clock"
    return "As of " + SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(Date(readWallMs))
  }

  companion object {
    /**
     * Four days. The last price of a Friday stays the last one until Monday, or Tuesday after a holiday, so a shorter
     * limit would empty the card over a weekend. It is also well under a week, so the weekday names one day only.
     */
    const val KEEP_MS = 4L * 24 * 60 * 60 * 1000
    const val REFRESH_MS = 30L * 60 * 1000
    const val RETRY_MS = 60_000L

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
                  ?.copy(symbols = symbols, checkedAtMs = nowMs) ?: HomeStockKeep(symbols)
        }

    /** Time to the next request. It follows the [answer], not what is shown, and ends when [kept] runs out. */
    fun waitMs(answer: StockAnswer, kept: HomeStockKeep, nowMs: Long): Long {
      val pace = if (answer is StockAnswer.Quotes && answer.quotes.isNotEmpty()) REFRESH_MS else RETRY_MS
      return if (kept.quotes.isEmpty()) pace else minOf(pace, kept.readAtMs + KEEP_MS - nowMs)
    }

    private fun dayOf(ms: Long, zone: TimeZone): Pair<Int, Int> =
        Calendar.getInstance(zone).run {
          timeInMillis = ms
          get(Calendar.YEAR) to get(Calendar.DAY_OF_YEAR)
        }
  }
}

/** Keeps this state up to date with the prices of [symbols] from [load] until cancelled. */
internal suspend fun MutableState<HomeStockKeep?>.keepStockPrices(
    symbols: List<String>,
    nowMs: () -> Long,
    wait: suspend (Long) -> Unit,
    load: suspend () -> StockAnswer,
) {
  while (true) {
    value = value?.beforeRequest(nowMs())
    val answer = load()
    val now = nowMs()
    val kept = HomeStockKeep.after(value, answer, symbols, now)
    value = kept
    wait(HomeStockKeep.waitMs(answer, kept, now))
  }
}
