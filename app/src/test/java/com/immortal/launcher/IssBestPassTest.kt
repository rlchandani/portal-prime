package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IssBestPassTest {
  private val now = 1_800_000_000_000L
  private fun pass(startMin: Long, peak: Int, visible: Boolean, lengthMin: Long = 6) = IssPasses.Pass(
      now + startMin * 60_000, now + (startMin + lengthMin / 2) * 60_000, now + (startMin + lengthMin) * 60_000,
      peak, "W", "S", "SE", visible)

  @Test fun theHighestVisiblePassLeadsEvenWhenADimmerOneComesFirst() {
    val low = pass(30, 23, visible = true)
    val high = pass(120, 61, visible = true)
    val daylight = pass(10, 80, visible = false)
    assertEquals(high, IssBestPass.best(listOf(daylight, low, high), now))
  }

  @Test fun equalPeaksPreferTheSoonerPass() {
    val first = pass(30, 40, visible = true)
    val later = pass(200, 40, visible = true)
    assertEquals(first, IssBestPass.best(listOf(later, first), now))
  }

  @Test fun beyondADayOrNothingVisibleFallsBackToTheNextPass() {
    val tomorrowNight = pass(26 * 60, 70, visible = true)
    val daylight = pass(10, 50, visible = false)
    assertNull(IssBestPass.best(listOf(daylight, tomorrowNight), now))
    assertEquals(daylight, IssBestPass.lead(listOf(daylight, tomorrowNight), now))
    assertNull(IssBestPass.lead(emptyList(), now))
  }

  @Test fun minutesOverheadIsWholeAndNeverZero() {
    assertEquals(6, IssBestPass.minutesOverhead(pass(0, 30, true, lengthMin = 6)))
    assertEquals(1, IssBestPass.minutesOverhead(pass(0, 30, true, lengthMin = 0)))
  }
}
