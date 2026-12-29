/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.immortal.launcher.AlpacaClient.StockAnswer
import com.immortal.launcher.AlpacaClient.StockQuote
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** A failed refresh keeps the last stock prices, always with their time, and never those of other keys. */
class HomeStockKeepTest {
  private companion object {
    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
    const val DAY = 24 * HOUR
    val AAPL = StockQuote("AAPL", 190.5, 2.5, 1.33)
    val MSFT = StockQuote("MSFT", 410.0, 10.0, 2.5)
    val BOTH = listOf("AAPL", "MSFT")
    val GOOD = StockAnswer.Quotes(listOf(AAPL, MSFT))
    val EMPTY = StockAnswer.Quotes(emptyList())
  }

  private fun after(previous: HomeStockKeep?, answer: StockAnswer, nowMs: Long, symbols: List<String> = BOTH) =
      HomeStockKeep.after(previous, answer, symbols, nowMs)

  // --- the rule ---

  @Test fun aFailureKeepsThePricesAndTheirTime() {
    val good = after(null, GOOD, 5 * MINUTE)
    assertNull("the latest prices need no time", good.checkedAtMs)
    val failed = after(good, StockAnswer.Failed, 35 * MINUTE)
    assertEquals(listOf(AAPL, MSFT), failed.shown(BOTH))
    assertEquals("a failure must not make the prices younger", 5 * MINUTE, failed.readAtMs)
    assertNotNull(failed.checkedAtMs)
  }

  @Test fun newPricesTakeTheTimeAwayAgain() {
    val failed = after(after(null, GOOD, 0L), StockAnswer.Failed, 30 * MINUTE)
    assertEquals(HomeStockKeep(BOTH, GOOD.quotes, 31 * MINUTE), after(failed, GOOD, 31 * MINUTE))
  }

  @Test fun anAnswerWithoutPricesReplacesTheOldOnes() {
    assertEquals(emptyList<StockQuote>(), after(after(null, GOOD, 0L), EMPTY, MINUTE).shown(BOTH))
  }

  @Test fun refusedKeysDropThePricesAtOnceAndALaterFailureDoesNotBringThemBack() {
    val refused = after(after(null, GOOD, 0L), StockAnswer.Refused, 30 * MINUTE)
    assertEquals(emptyList<StockQuote>(), refused.shown(BOTH))
    assertEquals(emptyList<StockQuote>(), after(refused, StockAnswer.Failed, 31 * MINUTE).shown(BOTH))
  }

  @Test fun aFailureWithNothingKeptShowsNoQuotes() {
    assertEquals(emptyList<StockQuote>(), after(null, StockAnswer.Failed, MINUTE).shown(BOTH))
  }

  @Test fun pricesStayOverALongWeekendButNotLonger() {
    val good = after(null, GOOD, MINUTE)
    assertEquals(2, after(good, StockAnswer.Failed, MINUTE + 4 * DAY - 1).quotes.size)
    assertTrue(after(good, StockAnswer.Failed, MINUTE + 4 * DAY).quotes.isEmpty())
    assertNull(good.beforeRequest(MINUTE + 4 * DAY))
  }

  // --- the ticker list ---

  @Test fun aRemovedTickerIsGoneBeforeTheNextAnswer() {
    val good = after(null, GOOD, 0L)
    assertEquals(listOf(MSFT), good.shown(listOf("MSFT")))
    assertEquals(listOf(MSFT), after(good, StockAnswer.Failed, MINUTE, listOf("MSFT")).shown(listOf("MSFT")))
  }

  @Test fun anAddedTickerWaitsForItsPriceWhileTheOthersStay() {
    val more = BOTH + "NVDA"
    val good = after(null, GOOD, 0L)
    assertEquals(listOf(AAPL, MSFT), good.shown(more))
    val failed = after(good, StockAnswer.Failed, MINUTE, more)
    assertEquals(listOf(AAPL, MSFT), failed.shown(more))
    assertNotNull(failed.checkedAtMs)
  }

  @Test fun aWhollyNewListIsLoadingUntilItWasAskedFor() {
    val good = after(null, GOOD, 0L)
    assertNull(good.shown(listOf("NVDA")))
    assertEquals(emptyList<StockQuote>(), after(good, StockAnswer.Failed, MINUTE, listOf("NVDA")).shown(listOf("NVDA")))
  }

  @Test fun withoutKeysThereAreNoRows() {
    val kept = after(null, GOOD, 0L)
    assertEquals(emptyList<StockQuote>(), HomeStocks(BOTH, configured = false, use24 = false, kept = kept).rows)
    assertEquals(GOOD.quotes, HomeStocks(BOTH, configured = true, use24 = false, kept = kept).rows)
    assertNull(HomeStocks(BOTH, configured = true, use24 = false, kept = null).rows)
  }

  // --- the time ---

  /** The time shown at [now] for prices read at [read], both UTC. */
  private fun timeText(read: String, now: String, use24: Boolean, zone: String = "UTC"): String? {
    val readMs = Instant.parse(read).toEpochMilli()
    val nowMs = Instant.parse(now).toEpochMilli()
    val elapsed = 7 * HOUR + (nowMs - readMs)
    return after(after(null, GOOD, 7 * HOUR), StockAnswer.Failed, elapsed)
        .timeText(elapsed, nowMs, use24, TimeZone.getTimeZone(zone), Locale.US)
  }

  @Test fun theTimeFollowsTheTwelveOrTwentyFourHourClock() {
    assertEquals("As of 9:41 PM", timeText("2026-12-28T21:41:00Z", "2026-12-28T22:30:00Z", use24 = false))
    assertEquals("As of 21:41", timeText("2026-12-28T21:41:00Z", "2026-12-28T22:30:00Z", use24 = true))
  }

  @Test fun pricesFromAnotherDayNameTheDay() {
    assertEquals("As of Mon 9:41 PM", timeText("2026-12-28T21:41:00Z", "2026-12-29T00:01:00Z", use24 = false))
    assertEquals("As of Mon 21:41", timeText("2026-12-28T21:41:00Z", "2026-12-31T08:00:00Z", use24 = true))
    assertEquals("the day of the Portal's own zone", "As of 16:41",
        timeText("2026-12-28T21:41:00Z", "2026-12-29T00:01:00Z", use24 = true, zone = "GMT-5"))
  }

  @Test fun theLatestPricesShowNoTime() {
    assertNull(after(null, GOOD, 0L).timeText(MINUTE, MINUTE, use24 = false))
  }

  // --- the refresh loop ---

  private class Run(val waits: List<Long>, val shownAt: Map<Long, HomeStockKeep?>)

  /** Runs the loop on a clock that only the waits move; requests from [untilMs] on never answer. */
  private fun refreshes(untilMs: Long, before: HomeStockKeep? = null, fromMs: Long = 0L, answer: (Long) -> StockAnswer): Run =
      runBlocking {
        var now = fromMs
        val waits = mutableListOf<Long>()
        val shownAt = linkedMapOf<Long, HomeStockKeep?>()
        val state = mutableStateOf(before)
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
          state.keepStockPrices(BOTH, nowMs = { now }, wait = { waits += it; now += it }) {
            shownAt[now] = state.value
            if (now >= untilMs) awaitCancellation()
            answer(now)
          }
        }
        job.cancel()
        Run(waits.toList(), shownAt.toMap())
      }

  @Test fun aFailedRefreshIsRetriedAfterAMinuteAlthoughPricesAreShown() {
    val run = refreshes(untilMs = 62 * MINUTE) { at -> if (at in 30 * MINUTE..31 * MINUTE) StockAnswer.Failed else GOOD }
    assertEquals(listOf(30 * MINUTE, MINUTE, MINUTE, 30 * MINUTE), run.waits)
    assertNull("an ordinary refresh does not flash the time", run.shownAt.getValue(30 * MINUTE)?.checkedAtMs)
    assertNotNull(run.shownAt.getValue(31 * MINUTE)?.checkedAtMs)
    assertNull(run.shownAt.getValue(62 * MINUTE)?.checkedAtMs)
  }

  @Test fun anEmptyAnswerAndRefusedKeysAreAlsoAskedAgainAfterAMinute() {
    for (answer in listOf(EMPTY, StockAnswer.Refused))
      assertEquals(listOf(MINUTE), refreshes(untilMs = MINUTE) { answer }.waits)
  }

  @Test fun theWaitEndsWhenThePricesRunOut() {
    val failed = after(after(null, GOOD, 0L), StockAnswer.Failed, 4 * DAY - 20_000L)
    assertEquals(20_000L, HomeStockKeep.waitMs(StockAnswer.Failed, failed, 4 * DAY - 20_000L))
  }

  @Test fun overduePricesShowTheirTimeWhileTheRequestIsOut() {
    val run = refreshes(untilMs = 0L, before = after(null, GOOD, 0L), fromMs = 9 * HOUR) { GOOD }
    val shown = run.shownAt.getValue(9 * HOUR)
    assertEquals(GOOD.quotes, shown?.quotes)
    assertNotNull(shown?.checkedAtMs)
  }

  // --- on the card ---

  private object NoNodes : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(index: Int, instance: Unit) = Unit
    override fun insertBottomUp(index: Int, instance: Unit) = Unit
    override fun remove(index: Int, count: Int) = Unit
    override fun move(from: Int, to: Int, count: Int) = Unit
    override fun onClear() = Unit
  }

  private var elapsed = 0L

  /** Composes [content] on this thread with [elapsed] as Android's clock; [test] gets "let everything settle". */
  private fun composed(content: @Composable () -> Unit, test: suspend (suspend () -> Unit) -> Unit) {
    Mockito.mockStatic(SystemClock::class.java).use { clock ->
      clock.`when`<Long> { SystemClock.elapsedRealtime() }.thenAnswer { elapsed }
      Mockito.mockStatic(Trace::class.java).use { Mockito.mockStatic(Log::class.java).use {
        runBlocking {
          val frames = BroadcastFrameClock()
          withContext(frames) {
            val recomposer = Recomposer(coroutineContext)
            val runner = launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
            val composition = Composition(NoNodes, recomposer)
            try {
              composition.setContent(content)
              test {
                repeat(20) {
                  Snapshot.sendApplyNotifications()
                  yield()
                  frames.sendFrame(0L)
                  yield()
                }
              }
            } finally {
              composition.dispose()
              recomposer.cancel()
              runner.cancel()
            }
          }
        }
      } }
    }
  }

  @Test fun otherKeysDropThePricesAtOnceEvenWhenTheirOwnRequestFails() {
    val prefs = ScreensaverTestPrefs(mapOf("key_id" to "generated-id", "key_secret" to "generated-secret"))
    Mockito.`when`(prefs.context.getSharedPreferences("immortal_alpaca", Context.MODE_PRIVATE)).thenReturn(prefs)
    var answer: StockAnswer = GOOD
    var kept: HomeStockKeep? = null
    composed({ kept = keptStockPrices(BOTH, configured = true) { answer } }) { settle ->
      settle()
      assertEquals(GOOD.quotes, kept?.quotes)
      answer = StockAnswer.Failed
      AlpacaConfig.setCredentials(prefs.context, "another-id", "another-secret")
      settle()
      assertEquals(HomeStockKeep(BOTH), kept)
    }
  }

  @Test fun anotherTickerListIsAskedForAtOnceAndAFailureKeepsTheOthersWithTheirTime() {
    var tickers by mutableStateOf(BOTH)
    var answer: StockAnswer = GOOD
    var kept: HomeStockKeep? = null
    composed({ kept = keptStockPrices(tickers, configured = true) { answer } }) { settle ->
      settle()
      answer = StockAnswer.Failed
      elapsed = MINUTE
      tickers = listOf("MSFT", "NVDA")
      settle()
      assertEquals(listOf(MSFT), kept?.shown(tickers))
      assertEquals(MINUTE, kept?.checkedAtMs)
    }
  }

  @Test fun comingBackToHomeShowsYesterdaysPricesWithTheirTimeWhileAsking() {
    var active by mutableStateOf(true)
    var online = true
    var kept: HomeStockKeep? = null
    composed({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active) {
        kept = keptStockPrices(BOTH, configured = true) { if (online) GOOD else awaitCancellation() }
      }
    }) { settle ->
      settle()
      assertNull(kept?.checkedAtMs)
      online = false
      active = false
      settle()
      elapsed = 14 * HOUR
      active = true
      settle()
      assertEquals(GOOD.quotes, kept?.quotes)
      assertEquals(14 * HOUR, kept?.checkedAtMs)
    }
  }
}
