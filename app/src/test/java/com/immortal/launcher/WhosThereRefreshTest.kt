package com.immortal.launcher

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The status pill refreshes itself at the next time it would change (quiet hours, a pause ending). */
class WhosThereRefreshTest {
  private val zone = TimeZone.getTimeZone("America/Los_Angeles")
  private fun at(h: Int, m: Int, day: Int = 4) = Calendar.getInstance(zone).apply {
    set(2026, Calendar.DECEMBER, day, h, m, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

  @Test fun theNextQuietEdgeIsWhenThePillChanges() {
    // Quiet 22:00-08:00: at 21:30 the next change is 22:00; at 23:00 it is 08:00 tomorrow.
    assertEquals(at(22, 0), WhosThereRefresh.next(at(21, 30), true, 22 * 60, 8 * 60, emptyList(), zone))
    assertEquals(at(8, 0, day = 5), WhosThereRefresh.next(at(23, 0), true, 22 * 60, 8 * 60, emptyList(), zone))
  }

  @Test fun quietHoursSwitchedOffDoNotSchedule() {
    assertNull(WhosThereRefresh.next(at(21, 30), false, 22 * 60, 8 * 60, emptyList(), zone))
  }

  @Test fun aPauseEndingSoonerWins_andPastPausesAreIgnored() {
    assertEquals(at(21, 45), WhosThereRefresh.next(at(21, 30), true, 22 * 60, 8 * 60, listOf(at(21, 45), at(20, 0)), zone))
    assertEquals(at(21, 45), WhosThereRefresh.next(at(21, 30), false, 0, 0, listOf(at(21, 45)), zone))
  }
}
