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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** A failed refresh keeps the last weather for three hours, and never another place's or unit's. */
class HomeWeatherKeepTest {
  private companion object {
    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
  }

  // --- the rule ---

  @Test fun aFailureAfterAGoodReadingKeepsIt() {
    val good = HomeWeatherKeep.after(null, "72", 5 * MINUTE)
    val failed = HomeWeatherKeep.after(good, null, 35 * MINUTE)
    assertEquals("72", failed?.shown(35 * MINUTE))
    assertEquals("a failure must not make the reading younger", 5 * MINUTE, failed?.readAtMs)
  }

  @Test fun aReadingIsShownForThreeHoursAndNoLonger() {
    val good = HomeWeatherKeep("72", MINUTE)
    assertEquals("72", good.shown(MINUTE + 2 * HOUR + 59 * MINUTE))
    assertNull(good.shown(MINUTE + 3 * HOUR))
    assertNull(good.shown(MINUTE + 3 * HOUR + MINUTE))
    assertNull(HomeWeatherKeep.after(good, null, MINUTE + 3 * HOUR + MINUTE))
  }

  @Test fun aNewReadingReplacesTheOldOneAndStartsItsOwnThreeHours() {
    val next = HomeWeatherKeep.after(HomeWeatherKeep("72", 0L), "65", 2 * HOUR)
    assertEquals("65", next?.shown(4 * HOUR))
  }

  @Test fun nothingWasEverReadSoNothingIsShown() {
    assertNull(HomeWeatherKeep.after<String>(null, null, MINUTE))
  }

  @Test fun aForecastIsKeptOnlyUntilItsDayEnds() {
    val good = HomeWeatherKeep.after(null, "H: 72", nowMs = HOUR, leftMs = 40 * MINUTE)
    assertEquals("H: 72", HomeWeatherKeep.after(good, null, HOUR + 39 * MINUTE)?.shown(HOUR + 39 * MINUTE))
    assertNull(HomeWeatherKeep.after(good, null, HOUR + 40 * MINUTE))
    val morning = HomeWeatherKeep.after(null, "H: 72", nowMs = HOUR, leftMs = 20 * HOUR)
    assertNull("three hours stay the limit", morning?.shown(4 * HOUR))
  }

  // --- the refresh loop ---

  private class Run(val waits: List<Long>, val shownAt: Map<Long, String?>)

  /**
   * Runs the loop on a clock that only the waits move. [answer] gets the time of each request; requests from [untilMs]
   * on never answer. [Run.shownAt] is what the card shows while each request is out.
   */
  private fun refreshes(
      untilMs: Long,
      once: Boolean = false,
      leftMs: (Long) -> Long? = { null },
      outlasts: Boolean = false,
      answer: (Long) -> String?,
  ): Run = runBlocking {
    var now = 0L
    val waits = mutableListOf<Long>()
    val shownAt = linkedMapOf<Long, String?>()
    val state = mutableStateOf<HomeWeatherKeep<String>?>(null)
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
      state.keepHomeWeather(once, nowMs = { now }, wait = { waits += it; now += it }, leftMs = { leftMs(now) },
          pause = { now += it }, outlasts = outlasts) {
        shownAt[now] = state.value?.reading
        if (now >= untilMs) awaitCancellation()
        answer(now)
      }
    }
    job.cancel()
    Run(waits.toList(), shownAt.toMap())
  }

  @Test fun aFailedRefreshIsRetriedAfterAMinuteWhileTheOldReadingStays() {
    val run = refreshes(untilMs = 33 * MINUTE) { at -> if (at == 0L) "72" else null }
    assertEquals(listOf(30 * MINUTE, MINUTE, MINUTE), run.waits)
    assertEquals(mapOf(0L to null, 30 * MINUTE to "72", 31 * MINUTE to "72", 33 * MINUTE to "72"), run.shownAt)
  }

  @Test fun aLongOutageShowsTheOldReadingForThreeHoursThenNothing() {
    val run = refreshes(untilMs = 3 * HOUR + 2 * MINUTE) { at -> if (at == 0L) "72" else null }
    assertEquals("ever later, at most a quarter of an hour",
        listOf(0L, 30L, 31L, 33L, 37L, 45L, 60L, 75L, 90L, 105L, 120L, 135L, 150L, 165L, 180L, 195L).map { it * MINUTE },
        run.shownAt.keys.toList())
    assertEquals("72", run.shownAt.getValue(165 * MINUTE))
    assertNull(run.shownAt[3 * HOUR])
    assertNull(run.shownAt[195 * MINUTE])
    assertEquals("a new visit waits a minute at most", MINUTE, run.waits.drop(1).maxOrNull())
  }

  @Test fun theWaitEndsWhenTheReadingRunsOut() {
    val kept = HomeWeatherKeep("72", 0L)
    assertEquals(20_000L, HomeWeatherKeep.waitMs(null, kept, 3 * HOUR - 20_000L))
    assertEquals(MINUTE, HomeWeatherKeep.waitMs(null, kept, HOUR))
    assertEquals(MINUTE, HomeWeatherKeep.waitMs(null, null, HOUR))
    assertEquals(30 * MINUTE, HomeWeatherKeep.waitMs("72", kept, 0L))
  }

  @Test fun theNetworkComingBackUpdatesTheCard() {
    val run = refreshes(untilMs = 61 * MINUTE) { at -> if (at == 0L) "72" else if (at < 31 * MINUTE) null else "65" }
    assertEquals(listOf(30 * MINUTE, MINUTE, 30 * MINUTE), run.waits)
    assertEquals("65", run.shownAt.getValue(61 * MINUTE))
  }

  @Test fun aNewForecastIsAskedForWhenTheDayEnds() {
    // Read 10 minutes before midnight; at midnight the server still has the old day once, then the new one.
    val midnight = 10 * MINUTE
    val run = refreshes(untilMs = 41 * MINUTE,
        leftMs = { at -> if (at <= midnight) midnight - at else 24 * HOUR + midnight - at }) { at ->
      if (at <= midnight) "yesterday" else "today"
    }
    assertEquals(listOf(10 * MINUTE, MINUTE, 30 * MINUTE), run.waits)
    assertEquals(mapOf(0L to null, midnight to null, 11 * MINUTE to null, 41 * MINUTE to "today"), run.shownAt)
  }

  @Test fun theHourlyStripMovesOnAtEveryQuarter() {
    assertEquals(45 * MINUTE, HomeWeatherHour.quarter(59 * MINUTE + 59_999L))
    assertEquals(HOUR, HomeWeatherHour.quarter(HOUR))
    assertEquals(MINUTE, HomeWeatherHour.nextCheckMs(46 * MINUTE))
    assertEquals(1L, HomeWeatherHour.nextCheckMs(HOUR - 1L))
    assertEquals(MINUTE, HomeWeatherHour.nextCheckMs(HOUR))
  }

  @Test fun aOncePerVisitReadingRetriesOnlyUntilItSucceeds() {
    val run = refreshes(untilMs = 5 * HOUR, once = true) { at -> if (at < 2 * MINUTE) null else "6:12" }
    assertEquals(listOf(MINUTE, MINUTE, 30 * MINUTE), run.waits)
    assertEquals(setOf(0L, MINUTE, 3 * MINUTE), run.shownAt.keys)
  }

  @Test fun aOncePerVisitReadingIsReadAgainWhenItsDayEndsWithHomeLeftOpen() {
    val midnight = 100 * MINUTE + 20_000L
    val run = refreshes(untilMs = 24 * HOUR, once = true,
        leftMs = { at -> if (at <= midnight) midnight - at else 24 * HOUR + midnight - at }) { at ->
      if (at <= midnight) "yesterday" else "today"
    }
    // One request, nothing more until midnight; the server still had the old day then, and the new one a minute later.
    assertEquals(listOf(30 * MINUTE, MINUTE, 30 * MINUTE), run.waits)
    assertEquals(mapOf(0L to null, midnight to null, midnight + MINUTE to null, midnight + 24 * HOUR to null), run.shownAt)
  }

  @Test fun withTheNetworkOffYesterdaysHighGoesAtMidnightAndTheSunTimesStay() {
    val midnight = 50 * MINUTE
    fun shown(outlasts: Boolean) = refreshes(untilMs = 53 * MINUTE, once = true, leftMs = { at -> midnight - at },
        outlasts = outlasts) { at -> if (at < midnight) "read" else null }.shownAt
    assertEquals(mapOf(0L to null, midnight to null, 51 * MINUTE to null, 53 * MINUTE to null), shown(outlasts = false))
    assertEquals(mapOf(0L to null, midnight to "read", 51 * MINUTE to "read", 53 * MINUTE to "read"), shown(outlasts = true))
  }

  @Test fun aNewDaysSunTimesReplaceYesterdays() {
    val midnight = 50 * MINUTE
    var ends = midnight // of the answer on screen, not of the day it is by now
    val run = refreshes(untilMs = 24 * HOUR, once = true, outlasts = true, leftMs = { at -> ends - at }) { at ->
      if (at < midnight) "6:12" else "6:13".also { ends = midnight + 24 * HOUR }
    }
    assertEquals(mapOf(0L to null, midnight to "6:12", midnight + 24 * HOUR to "6:13"), run.shownAt)
  }

  /** A Portal clock a day ahead: every answer is over when it comes. */
  @Test fun aDayThatNeverMatchesIsAskedForLessAndLess() {
    fun run(outlasts: Boolean) =
        refreshes(untilMs = HOUR, once = true, leftMs = { -1L }, outlasts = outlasts) { "read" }.shownAt
    val times = listOf(0L, 1L, 3L, 7L, 15L, 30L, 45L, 60L).map { it * MINUTE }
    assertEquals(times.associateWith { null }, run(outlasts = false))
    assertEquals(times.associateWith { if (it == 0L) null else "read" }, run(outlasts = true))
  }

  @Test fun theNetworkComingBackEndsALongWaitAtOnce() = runBlocking {
    val returns = MutableStateFlow(0)
    val state = mutableStateOf<HomeWeatherKeep<String>?>(null)
    var asked = 0
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
      state.keepHomeWeather(once = true, nowMs = { 0L }, wait = {}, pause = { awaitCancellation() }, networkReturns = returns) {
        asked++
        if (asked < 3) null else "72"
      }
    }
    repeat(10) { yield() }
    assertEquals("in its second, longer wait", 2, asked)
    returns.value++
    repeat(10) { yield() }
    assertEquals(3, asked)
    assertEquals("72", state.value?.reading)
    job.cancel()
  }

  @Test fun aNetworkThatCameBackDuringTheRequestIsNotMissed() = runBlocking {
    val returns = MutableStateFlow(0)
    var asked = 0
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
      mutableStateOf<HomeWeatherKeep<String>?>(null).keepHomeWeather(once = true, nowMs = { 0L },
          wait = { awaitCancellation() }, networkReturns = returns) {
        if (asked++ == 0) returns.value++
        null
      }
    }
    repeat(10) { yield() }
    assertEquals(2, asked)
    job.cancel()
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

  @Test fun anotherUnitDropsTheReadingEvenWhenItsOwnFetchFails() {
    var unit by mutableStateOf("fahrenheit")
    var answer: String? = "72"
    var shown: String? = "nothing composed"
    composed({ shown = keptHomeWeather<String>(unit) { answer } }) { settle ->
      settle()
      assertEquals("72", shown)
      answer = null
      unit = "celsius"
      settle()
      assertNull(shown)
    }
  }

  @Test fun aNewUnitIsLoadingUntilItsRequestHasReallyFailed() {
    var unit by mutableStateOf("fahrenheit")
    var answer = CompletableDeferred<String?>()
    var shown = HomeWeatherAnswer<String>("nothing composed", failed = true)
    composed({ shown = answeredHomeWeather<String>(unit) { answer.await() } }) { settle ->
      settle()
      assertEquals("the first request", null to "Loading…", shown.reading to shown.missing)
      answer.complete("72")
      settle()
      assertEquals("72", shown.reading)

      answer = CompletableDeferred()
      unit = "celsius"
      settle()
      assertEquals("never 72 as celsius", null to "Loading…", shown.reading to shown.missing)
      answer.complete(null)
      settle()
      assertEquals(null to "Weather unavailable", shown.reading to shown.missing)

      answer = CompletableDeferred()
      unit = "fahrenheit"
      settle()
      assertEquals("the other unit's failure is not this one's", null to "Loading…", shown.reading to shown.missing)
      answer.complete("73")
      settle()
      assertEquals("73", shown.reading)
    }
  }

  @Test fun aNewPlaceIsLoadingAfterAnotherPlacesFailure() {
    var answer = CompletableDeferred<String?>(null as String?)
    var shown = HomeWeatherAnswer<String>("nothing composed", failed = false)
    composed({ shown = answeredHomeWeather<String>("celsius") { answer.await() } }) { settle ->
      settle()
      assertEquals(null to "Weather unavailable", shown.reading to shown.missing)
      answer = CompletableDeferred()
      val prefs = ScreensaverTestPrefs()
      Mockito.`when`(prefs.context.getSharedPreferences("immortal_weather", Context.MODE_PRIVATE)).thenReturn(prefs)
      Weather.onPlaceChanged(prefs.context)
      settle()
      assertEquals(null to "Loading…", shown.reading to shown.missing)
      answer.complete("11")
      settle()
      assertEquals("11", shown.reading)
    }
  }

  @Test fun aUnitChangedElsewhereNeverLeavesTheOldUnitBesideTheNew() {
    var saved = false // celsius; the change arrives without this screen being resumed
    var forecastOnline = true
    val pairs = mutableListOf<Pair<String?, String?>>()
    var active by mutableStateOf(true)
    composed({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active) {
        var fahrenheit by remember { mutableStateOf(false) }
        val unit = fahrenheit
        fun name() = if (saved) "F" else "C"
        val now = keptHomeWeather<String>(unit) {
          readInUnit(unit, { saved }, { fahrenheit = it }, EmptyCoroutineContext) { name() }
        }
        val forecast = keptHomeWeather<String>(unit) {
          readInUnit(unit, { saved }, { fahrenheit = it }, EmptyCoroutineContext) { if (forecastOnline) name() else null }
        }
        pairs += now to forecast
      }
    }) { settle ->
      settle()
      assertEquals("C" to "C", pairs.last())
      saved = true
      forecastOnline = false
      active = false
      settle()
      elapsed = HOUR // both refreshes are due
      active = true
      settle()
      assertEquals("F" to null, pairs.last())
      assertTrue(pairs.toString(), pairs.none { (now, forecast) -> now != null && forecast != null && now != forecast })
    }
  }

  @Test fun anotherPlaceDropsTheReadingEvenWhenItsOwnFetchFails() {
    var answer: String? = "72"
    var shown: String? = "nothing composed"
    composed({ shown = keptHomeWeather<String>("fahrenheit") { answer } }) { settle ->
      settle()
      assertEquals("72", shown)
      answer = null
      val prefs = ScreensaverTestPrefs()
      Mockito.`when`(prefs.context.getSharedPreferences("immortal_weather", Context.MODE_PRIVATE)).thenReturn(prefs)
      Weather.onPlaceChanged(prefs.context)
      settle()
      assertNull(shown)
    }
  }

  @Test fun comingBackToHomeShowsARecentReadingButNotAnOldOne() {
    var active by mutableStateOf(true)
    var online = true
    var shown: String? = "nothing composed"
    composed({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active) {
        shown = keptHomeWeather<String>("fahrenheit") { if (online) "72" else awaitCancellation() }
      }
    }) { settle ->
      settle()
      online = false
      for ((backAt, expected) in listOf(2 * HOUR to "72", 4 * HOUR to null)) {
        active = false
        settle()
        elapsed = backAt
        active = true
        settle()
        assertEquals("back after ${backAt / HOUR} h", expected, shown)
      }
    }
  }
}
