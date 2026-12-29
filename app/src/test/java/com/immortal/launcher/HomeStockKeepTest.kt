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
import androidx.compose.runtime.mutableIntStateOf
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

  private fun time(kept: HomeStockKeep?, nowMs: Long) =
      kept?.timeText(nowMs, nowMs, use24 = true, TimeZone.getTimeZone("UTC"), Locale.US)

  // --- the rule ---

  @Test fun aFailureKeepsThePricesAndTheirTime() {
    val good = after(null, GOOD, 5 * MINUTE)
    assertNull("the latest prices need no time", time(good, 6 * MINUTE))
    val failed = after(good, StockAnswer.Failed, 35 * MINUTE)
    assertEquals(listOf(AAPL, MSFT), failed.shown(BOTH))
    assertEquals("a failure must not make the prices younger", 5 * MINUTE, failed.readAtMs)
    assertNotNull(time(failed, 35 * MINUTE))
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
    assertNotNull(good.current(MINUTE + 4 * DAY - 1))
    assertNull(good.current(MINUTE + 4 * DAY))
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
    assertNotNull(time(failed, MINUTE))
  }

  @Test fun aWhollyNewListIsLoadingUntilItWasAskedFor() {
    val good = after(null, GOOD, 0L)
    assertNull(good.shown(listOf("NVDA")))
    assertEquals(emptyList<StockQuote>(), after(good, StockAnswer.Failed, MINUTE, listOf("NVDA")).shown(listOf("NVDA")))
  }

  @Test fun withoutKeysThereAreNoRows() {
    val kept = after(null, GOOD, 0L)
    assertEquals(emptyList<StockQuote>(), HomeStocks(BOTH, configured = false, kept = kept).rows)
    assertEquals(GOOD.quotes, HomeStocks(BOTH, configured = true, kept = kept).rows)
    assertNull(HomeStocks(BOTH, configured = true, kept = null).rows)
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
    val good = after(null, GOOD, 0L)
    assertNull(time(good, MINUTE))
    assertNull("an ordinary refresh does not flash the time", time(good, 30 * MINUTE + 20_000L))
  }

  @Test fun overduePricesShowTheirTimeFromTheClockAlone() {
    assertEquals("As of 00:00", time(after(null, GOOD, 0L), 9 * HOUR))
  }

  @Test fun theCardIsDrawnAgainAtTheMomentThePricesBecomeOverdue() {
    val good = after(null, GOOD, 0L)
    val wait = good.redrawInMs(10 * MINUTE, wallMs = 0L)!!
    assertNull(time(good, 10 * MINUTE + wait - 1))
    assertNotNull(time(good, 10 * MINUTE + wait))
    assertNull("nothing to draw", HomeStockKeep(BOTH, failed = true).redrawInMs(0L, wallMs = 0L))
  }

  @Test fun olderPricesAreDrawnAgainWhenANewDayBegins() {
    val failed = after(after(null, GOOD, 0L), StockAnswer.Failed, 30 * MINUTE)
    val utc = TimeZone.getTimeZone("UTC")
    assertEquals(2 * MINUTE, failed.redrawInMs(30 * MINUTE, wallMs = DAY - 2 * MINUTE, zone = utc))
    assertEquals("a set clock is noticed", 15 * MINUTE, failed.redrawInMs(30 * MINUTE, wallMs = 9 * HOUR, zone = utc))
  }

  @Test fun theTimeNamesItsRowsOnlyBesideOtherPrices() {
    val stocks = HomeStocks(BOTH, configured = true, kept = after(null, GOOD, 0L), time = "As of 21:41")
    assertEquals("As of 21:41", stocks.asOf(maxRows = 5))
    assertEquals("As of 21:41: AAPL, MSFT", stocks.asOf(maxRows = 5, alone = false))
    assertEquals("As of 21:41: AAPL", stocks.asOf(maxRows = 1, alone = false))
    assertNull("fresh prices", stocks.copy(time = null).asOf(maxRows = 5, alone = false))
    assertNull("no rows", stocks.copy(tickers = listOf("NVDA")).asOf(maxRows = 5))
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
          state.keepStockPrices(BOTH, mutableIntStateOf(0), nowMs = { now }, wait = { waits += it; now += it }) {
            shownAt[now] = state.value
            if (now >= untilMs) awaitCancellation()
            answer(now)
          }
        }
        job.cancel()
        Run(waits.toList(), shownAt.toMap())
      }

  @Test fun failedRefreshesAreRetriedMoreAndMoreSlowlyAlthoughPricesAreShown() {
    val run = refreshes(untilMs = 113 * MINUTE) { at -> if (at == 0L) GOOD else StockAnswer.Failed }
    assertEquals(listOf(30L, 1L, 2L, 5L, 15L, 30L, 30L).map { it * MINUTE }, run.waits)
    assertTrue(run.shownAt.filterKeys { it > 0L }.values.all { it?.quotes == GOOD.quotes })
  }

  @Test fun pricesStartTheStepsAgain() {
    val run = refreshes(untilMs = 34 * MINUTE) { at -> if (at == 3 * MINUTE) GOOD else StockAnswer.Failed }
    assertEquals(listOf(1L, 2L, 30L, 1L).map { it * MINUTE }, run.waits)
  }

  @Test fun anEmptyAnswerSlowsDownTooAndRefusedKeysWaitHalfAnHourAtOnce() {
    assertEquals(listOf(MINUTE, 2 * MINUTE, 5 * MINUTE), refreshes(untilMs = 8 * MINUTE) { EMPTY }.waits)
    assertEquals(listOf(30 * MINUTE), refreshes(untilMs = 30 * MINUTE) { StockAnswer.Refused }.waits)
  }

  @Test fun theWaitEndsWhenThePricesRunOut() {
    val now = 4 * DAY - 20_000L
    val failed = after(after(null, GOOD, 0L), StockAnswer.Failed, now)
    assertEquals(20_000L, HomeStockKeep.waitMs(StockAnswer.Failed, misses = 9, kept = failed, nowMs = now))
  }

  @Test fun aNetworkCountsAsBackOnlyAfterItWasGone() = runBlocking {
    val answers = ArrayDeque(listOf(true, true, false, false, true))
    var waits = 0
    awaitNetworkReturn(mutableStateOf(false), online = { answers.removeFirst() }, wait = { waits++ })
    assertTrue(answers.isEmpty())
    assertEquals(4, waits)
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
  private var online = true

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
    composed({ kept = keptStockPrices(BOTH, configured = true, online = { online }) { answer } }) { settle ->
      settle()
      assertEquals(GOOD.quotes, kept?.quotes)
      answer = StockAnswer.Failed
      AlpacaConfig.setCredentials(prefs.context, "another-id", "another-secret")
      settle()
      assertEquals(HomeStockKeep(BOTH, failed = true), kept)
    }
  }

  @Test fun anotherTickerListIsAskedForAtOnceAndAFailureKeepsTheOthersWithTheirTime() {
    var tickers by mutableStateOf(BOTH)
    var answer: StockAnswer = GOOD
    var kept: HomeStockKeep? = null
    composed({ kept = keptStockPrices(tickers, configured = true, online = { online }) { answer } }) { settle ->
      settle()
      answer = StockAnswer.Failed
      elapsed = MINUTE
      tickers = listOf("MSFT", "NVDA")
      settle()
      assertEquals(listOf(MSFT), kept?.shown(tickers))
      assertNotNull(time(kept, elapsed))
    }
  }

  @Test fun theNetworkComingBackEndsALongWait() {
    var active by mutableStateOf(true)
    var requests = 0
    online = false
    composed({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active) {
        keptStockPrices(BOTH, configured = true, online = { online }) { requests++; StockAnswer.Failed }
      }
    }) { settle ->
      settle()
      assertEquals(1, requests)
      active = false
      settle()
      active = true
      settle()
      assertEquals("still offline, so the wait goes on", 1, requests)
      active = false
      settle()
      online = true
      active = true
      settle()
      assertEquals(2, requests)
    }
  }

  @Test fun anotherPersonNeverSeesTheInterestsOfTheOneBefore() {
    var who by mutableStateOf("one")
    var answers = true
    var shown: String? = "nothing composed"
    composed({ val person = who; shown = interestsOf(person, 0) { if (answers) person else awaitCancellation() } }) { settle ->
      settle()
      assertEquals("one", shown)
      answers = false
      who = "two"
      settle()
      assertNull(shown)
    }
  }
}
