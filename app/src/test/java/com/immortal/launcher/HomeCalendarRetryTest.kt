/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home's calendar after a failed read: soon again, silently, and at once when the network is back. */
class HomeCalendarRetryTest {
  /**
   * The minutes at which the calendar is asked for, on a clock that only the waits move. [good] says whether the request
   * of that minute works; the one from [untilMinute] on never answers.
   */
  private fun asked(untilMinute: Long, refreshMinutes: Long = 30, good: (Long) -> Boolean): List<Long> = runBlocking {
    var now = 0L
    val asked = mutableListOf<Long>()
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
      mutableStateOf("").keepHomeCalendar(HomeCalendarPace(), nowMs = { now }, failed = { it == BAD }, reading = { it },
          wait = { now += it }, networkReturns = MutableStateFlow(0), refreshMs = refreshMinutes * MINUTE) {
        val minute = now / MINUTE
        asked += minute
        if (minute >= untilMinute) awaitCancellation()
        if (good(minute)) "events" else BAD
      }
    }
    job.cancel()
    asked.toList()
  }

  @Test fun aFailedReadIsTriedAgainEverLaterButAtLeastEveryQuarter() =
      assertEquals(listOf(0L, 1L, 3L, 7L, 15L, 30L, 45L, 60L), asked(60) { false })

  @Test fun aGoodReadRestsForHalfAnHourAndANewFailureStartsWithAMinute() {
    assertEquals(listOf(0L, 30L, 60L), asked(60) { true })
    assertEquals(listOf(0L, 1L, 3L, 33L, 34L, 36L), asked(36) { it == 3L })
  }

  @Test fun aCardThatRefreshesMoreOftenNeverWaitsLongerAfterAFailure() {
    assertEquals(listOf(0L, 10L, 20L), asked(20, refreshMinutes = 10) { true })
    assertEquals(listOf(0L, 1L, 3L, 7L, 15L, 25L), asked(25, refreshMinutes = 10) { false })
  }

  /** Runs with waits that only a network return can end. [answers] are given one by one, the last one again and again. */
  private fun withReturns(vararg answers: String, during: (request: Int, returns: MutableStateFlow<Int>) -> Unit = { _, _ -> },
      test: suspend (returns: MutableStateFlow<Int>, asked: () -> Int, shown: () -> String) -> Unit): Unit = runBlocking {
    val returns = MutableStateFlow(0)
    val state = mutableStateOf("")
    var asked = 0
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
      state.keepHomeCalendar(HomeCalendarPace(), nowMs = { 0L }, failed = { it == BAD }, reading = { it },
          wait = { awaitCancellation() }, networkReturns = returns) {
        asked++
        during(asked, returns)
        answers.getOrElse(asked - 1) { answers.last() }
      }
    }
    settle()
    test(returns, { asked }, { state.value })
    job.cancel()
  }

  private suspend fun settle() = repeat(10) { yield() }

  @Test fun aNetworkReturnEndsTheWaitAfterAFailureAtOnce() = withReturns(BAD, "events") { returns, asked, shown ->
    assertEquals(1, asked())
    returns.value++
    settle()
    assertEquals(2, asked())
    assertEquals("events", shown())
  }

  @Test fun aNetworkReturnDuringTheRequestIsNotMissed() =
      withReturns(BAD, during = { request, returns -> if (request == 1) returns.value++ }) { _, asked, _ ->
        assertEquals("once more, then it waits", 2, asked())
      }

  @Test fun aNetworkReturnAfterAGoodReadDownloadsNothing() = withReturns("events") { returns, asked, _ ->
    returns.value++
    settle()
    assertEquals(1, asked())
  }

  @Test fun onlyAReadAfterAGoodOneSaysItIsRefreshing() = runBlocking {
    var now = 0L
    var reads = 0
    val marked = mutableListOf<Int>()
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
      mutableStateOf("").keepHomeCalendar(HomeCalendarPace(), nowMs = { now }, failed = { it == BAD },
          reading = { marked += reads; it }, wait = { now += it }, networkReturns = MutableStateFlow(0)) {
        when (++reads) {
          4 -> "events"
          6 -> awaitCancellation()
          else -> BAD
        }
      }
    }
    job.cancel()
    assertEquals("the first, and the one after the good fourth", listOf(0, 4), marked)
  }

  // --- on the card ---

  @Test fun aHiddenHomeAsksNothingAndANewVisitWaitsAMinuteAtMost() {
    val active = mutableStateOf(true)
    val asked = mutableListOf<Boolean>()
    val home = HomeComposition()
    home.run({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active.value) {
        produceHomeCalendar("", URL, "UTC", 0, none = { "none" }, reading = { held, _ -> held },
            failed = { it == BAD }) { _, first -> asked += first; BAD }
      }
    }) { settle ->
      suspend fun visitAt(elapsedMs: Long): Int {
        active.value = false
        settle()
        home.elapsed = elapsedMs
        settle()
        val hidden = asked.size
        active.value = true
        settle()
        return asked.size - hidden
      }
      home.elapsed = 1L
      settle()
      assertEquals(1, asked.size)
      assertEquals("not a minute yet", 0, visitAt(30_000L))
      assertEquals("a minute after the first", 1, visitAt(MINUTE + 1L))
      assertEquals("two minutes are due, but it is a new visit", 1, visitAt(2 * MINUTE + 2L))
      assertEquals("only the first is the first", listOf(true, false, false), asked)
    }
  }

  @Test fun anotherAddressIsReadAtOnceWhileTheOldOneWaits() {
    val url = mutableStateOf(URL)
    val asked = mutableListOf<String>()
    HomeComposition().run({
      produceHomeCalendar("", url.value, "UTC", 0, none = { "none" }, reading = { held, _ -> held },
          failed = { it == BAD }) { source, first -> asked += "$source $first"; BAD }
    }) { settle ->
      settle()
      url.value = OTHER
      settle()
      assertEquals(listOf("$URL true", "$OTHER true"), asked)
    }
  }

  /** The cards need a screen, so only the text can tell what they call a failure. */
  @Test fun bothCardsSayWhenTheirReadFailed() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }
    assertTrue("failed = { it.unavailable }" in File(root, "ApprovedHomeCalendar.kt").readText())
    assertTrue("failed = { it.result.unavailable }" in File(root, "HomeTodayWidget.kt").readText())
  }

  private companion object {
    const val MINUTE = 60_000L
    const val BAD = "bad"
    const val URL = "https://example.test/calendar.ics"
    const val OTHER = "https://example.test/other.ics"
  }
}
