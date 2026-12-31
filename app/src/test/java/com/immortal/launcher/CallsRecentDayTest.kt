/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The call list left open: its days move on at midnight, and a question nobody answered goes away. */
class CallsRecentDayTest {
  private val utc = TimeZone.getTimeZone("UTC")

  private fun ms(at: String) = Instant.parse(at).toEpochMilli()

  private fun call(id: String, at: String): RecentItem = RecentItem.Call(CallHistoryEntry(id, "peer", "Attic", CallDirection.INCOMING,
      CallKind.CALL, CallEndReason.MISSED, ms(at), 0L))

  private val rows = listOf(call("late", "2026-12-30T23:50:00Z"), call("early", "2026-12-30T01:30:00Z"),
      call("before", "2026-12-29T12:00:00Z"), call("old", "2026-12-20T12:00:00Z"))

  private fun days(now: String, zone: TimeZone = utc) = CallDays.of(rows, ms(now), zone)

  private fun told(days: CallDays) = days.groups.map { g -> g.day to g.rows.map { it.key } }

  @Test fun todayBecomesYesterdayAtMidnight() {
    assertEquals(listOf("Today" to listOf("c-late", "c-early"), "Yesterday" to listOf("c-before"), "Earlier" to listOf("c-old")),
        told(days("2026-12-30T23:59:59Z")))
    assertEquals(listOf("Yesterday" to listOf("c-late", "c-early"), "Earlier" to listOf("c-before", "c-old")),
        told(days("2026-12-31T00:00:00Z")))
  }

  @Test fun theDayIsThatOfThePortalsZone() {
    val west = TimeZone.getTimeZone("GMT-5")
    assertEquals(listOf("Today" to listOf("c-late"), "Yesterday" to listOf("c-early", "c-before"), "Earlier" to listOf("c-old")),
        told(days("2026-12-31T00:00:00Z", west)))
    assertEquals("GMT-05:00", days("2026-12-31T00:00:00Z", west).zoneId)
  }

  /** The list finds its place again by the key at its top: a heading must not take its key to another place. */
  @Test fun aHeadingKeepsItsPlaceOverMidnight() {
    fun keys(days: CallDays) = days.groups.flatMap { g -> listOf(g.key) + g.rows.map { it.key } }
    val before = keys(days("2026-12-30T23:59:59Z"))
    val after = keys(days("2026-12-31T00:00:00Z"))
    assertEquals(after, before.filter { it in after })
    assertEquals("no key twice", before.size, before.toSet().size)
  }

  @Test fun theOpenListFollowsTheMinuteAndIsNotDrawnForNothing() {
    val clock = mutableStateOf(Date(ms("2026-12-30T23:58:00Z")))
    var drawn = 0
    var first = ""
    HomeComposition().run({
      val days by rememberByMinute(clock, rows) { CallDays.of(rows, it, utc) }
      first = days.groups.first().day
      drawn++
    }) { settle ->
      settle()
      clock.value = Date(ms("2026-12-30T23:59:00Z"))
      settle()
      assertEquals("Today" to 1, first to drawn)
      clock.value = Date(ms("2026-12-31T00:00:00Z"))
      settle()
      assertEquals("Yesterday" to 2, first to drawn)
    }
  }

  @Test fun theQuestionGoesAwayByItselfAndWithTheFilter() {
    var filter by mutableStateOf(CallHistoryFilter.ALL)
    var time = CompletableDeferred<Unit>()
    lateinit var asks: MutableState<Boolean>
    HomeComposition().run({ asks = rememberTapAgain(filter) { time.await() } }) { settle ->
      settle()
      assertFalse(asks.value)
      asks.value = true
      settle()
      assertTrue("still asking", asks.value)
      time.complete(Unit)
      settle()
      assertFalse("the time is over", asks.value)
      time = CompletableDeferred()
      asks.value = true
      settle()
      filter = CallHistoryFilter.MISSED
      settle()
      assertFalse("another list", asks.value)
    }
  }
}
