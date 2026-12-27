/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoomLookFixtures.at
import com.immortal.launcher.RoomLookFixtures.plus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** One a minute, six an hour, twenty a day, whatever happens to the clock. */
class RoomLookLimitsTest {
  private val noon = at("12:00")
  private val minute = RoomLookLimits.MINUTE_MS
  private val hour = RoomLookLimits.HOUR_MS
  private val day = RoomLookLimits.DAY_MS

  /** [count] requests [gapMs] apart, the last one at [last]. */
  private fun requests(count: Int, gapMs: Long, last: RoomLookMoment = noon) =
      (count - 1 downTo 0).map { last.plus(-it * gapMs) }

  @Test fun oneAMinute() {
    assertEquals(RoomLookRefusal.ONE_A_MINUTE, RoomLookLimits.refusal(listOf(noon), noon.plus(minute - 1)))
    assertNull(RoomLookLimits.refusal(listOf(noon), noon.plus(minute)))
  }

  @Test fun sixAnHour() {
    val six = requests(6, 2 * minute)
    assertEquals(RoomLookRefusal.SIX_AN_HOUR, RoomLookLimits.refusal(six, noon.plus(2 * minute)))
    assertNull(RoomLookLimits.refusal(six.drop(1), noon.plus(2 * minute)))
    assertNull("the first one is an hour old", RoomLookLimits.refusal(six, six.first().plus(hour)))
  }

  @Test fun twentyADay() {
    val twenty = requests(20, 30 * minute)
    assertEquals(RoomLookRefusal.TWENTY_A_DAY, RoomLookLimits.refusal(twenty, noon.plus(30 * minute)))
    assertNull(RoomLookLimits.refusal(twenty, twenty.first().plus(day)))
  }

  @Test fun theListKeepsOneDayOnly() {
    val old = noon.plus(-day)
    assertEquals(listOf(noon, noon.plus(minute)), RoomLookLimits.record(listOf(old, noon), noon.plus(minute)))
  }

  @Test fun settingTheClockForwardFreesNothing() {
    val now = noon.plus(1_000).let { it.copy(wallMs = it.wallMs + 3 * day) }
    assertEquals(RoomLookRefusal.ONE_A_MINUTE, RoomLookLimits.refusal(listOf(noon), now))
  }

  @Test fun settingTheClockBackBlocksNoLongerThanTheLimit() {
    val now = noon.plus(minute).let { it.copy(wallMs = it.wallMs - 3 * day) }
    assertNull(RoomLookLimits.refusal(listOf(noon), now))
  }

  @Test fun aRestartKeepsTheCount() {
    val now = noon.plus(30_000).copy(elapsedMs = 5_000, boot = noon.boot + 1)
    assertEquals(RoomLookRefusal.ONE_A_MINUTE, RoomLookLimits.refusal(listOf(noon), now))
    assertNull(RoomLookLimits.refusal(listOf(noon), now.plus(minute)))
  }

  @Test fun aRestartThatLostTheClockCountsFromTheRestart() {
    val lost = RoomLookMoment(wallMs = 1_000, elapsedMs = 20_000, boot = noon.boot + 1)
    assertEquals(20_000L, RoomLookLimits.ageMs(noon, lost))
    assertEquals(RoomLookRefusal.ONE_A_MINUTE, RoomLookLimits.refusal(listOf(noon), lost))
    assertNull(RoomLookLimits.refusal(listOf(noon), lost.plus(minute)))
  }

  @Test fun withoutABootCountAFutureRequestCountsAsNew() {
    val unknown = noon.copy(wallMs = noon.wallMs - hour, elapsedMs = 10 * day, boot = -1)
    assertEquals(0L, RoomLookLimits.ageMs(noon, unknown))
  }
}
