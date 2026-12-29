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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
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

  // --- the refresh loop ---

  private class Run(val waits: List<Long>, val shownAt: Map<Long, String?>)

  /**
   * Runs the loop on a clock that only the waits move. [answer] gets the time of each request; requests from [untilMs]
   * on never answer. [Run.shownAt] is what the card shows while each request is out.
   */
  private fun refreshes(untilMs: Long, once: Boolean = false, answer: (Long) -> String?): Run = runBlocking {
    var now = 0L
    val waits = mutableListOf<Long>()
    val shownAt = linkedMapOf<Long, String?>()
    val state = mutableStateOf<HomeWeatherKeep<String>?>(null)
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
      state.keepHomeWeather(once, nowMs = { now }, wait = { waits += it; now += it }) {
        shownAt[now] = state.value?.reading
        if (now >= untilMs) awaitCancellation()
        answer(now)
      }
    }
    job.cancel()
    Run(waits.toList(), shownAt.toMap())
  }

  @Test fun aFailedRefreshIsRetriedAfterAMinuteWhileTheOldReadingStays() {
    val run = refreshes(untilMs = 32 * MINUTE) { at -> if (at == 0L) "72" else null }
    assertEquals(listOf(30 * MINUTE, MINUTE, MINUTE), run.waits)
    assertEquals(mapOf(0L to null, 30 * MINUTE to "72", 31 * MINUTE to "72", 32 * MINUTE to "72"), run.shownAt)
  }

  @Test fun aLongOutageShowsTheOldReadingForThreeHoursThenNothing() {
    val run = refreshes(untilMs = 3 * HOUR + 2 * MINUTE) { at -> if (at == 0L) "72" else null }
    assertEquals("72", run.shownAt.getValue(2 * HOUR + 59 * MINUTE))
    assertTrue(3 * HOUR in run.shownAt)
    assertNull(run.shownAt[3 * HOUR])
    assertNull(run.shownAt[3 * HOUR + MINUTE])
    assertEquals("still trying every minute", MINUTE, run.waits.last())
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

  @Test fun aOncePerVisitReadingRetriesOnlyUntilItSucceeds() {
    val run = refreshes(untilMs = 5 * HOUR, once = true) { at -> if (at < 2 * MINUTE) null else "6:12" }
    assertEquals(listOf(MINUTE, MINUTE, 30 * MINUTE), run.waits)
    assertEquals(setOf(0L, MINUTE, 2 * MINUTE), run.shownAt.keys)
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
