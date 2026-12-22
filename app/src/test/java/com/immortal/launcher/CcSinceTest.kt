package com.immortal.launcher

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CcSinceTest {
  private val zone = TimeZone.getDefault()
  private fun at(day: Int, h: Int, m: Int) = Calendar.getInstance(zone).apply {
    set(2026, Calendar.DECEMBER, day, h, m, 0); set(Calendar.MILLISECOND, 0)
  }.timeInMillis
  private val time: (Long) -> String = { "T" }

  @Test fun sinceSaysWhichDayOnceItIsNotToday() {
    val now = at(4, 22, 0)
    assertEquals("T", CcSince.label(at(4, 19, 31), now, time, zone))
    assertEquals("Yesterday T", CcSince.label(at(3, 19, 31), now, time, zone))
    assertTrue(CcSince.label(at(1, 19, 31), now, time, zone).endsWith(" T"))
    assertEquals("Nov 22", CcSince.label(Calendar.getInstance(zone).apply {
      set(2026, Calendar.NOVEMBER, 22, 9, 0) }.timeInMillis, now, time, zone))
  }

  @Test fun yesterdayIsStillYesterdayOnNewYearsDay() {
    val newYear = Calendar.getInstance(zone).apply { set(2027, Calendar.JANUARY, 1, 9, 0, 0) }.timeInMillis
    assertEquals("Yesterday T", CcSince.label(at(31, 22, 0), newYear, time, zone))
    assertTrue(CcSince.label(at(28, 22, 0), newYear, time, zone).endsWith(" T"))
    assertEquals("Dec 25", CcSince.label(at(25, 22, 0), newYear, time, zone))
  }

  @Test fun seenAlertsStayBoundedAndNeverForgetAnActiveOne() {
    var seen: Set<String>? = null
    repeat(2_000) { seen = CcSince.seen(seen, listOf("door:$it"), cap = 100) }
    assertEquals(100, seen!!.size)
    assertTrue("door:1999" in seen!!)
    val active = (0 until 150).map { "leak:$it" }
    val kept = CcSince.seen(seen, active, cap = 100)
    assertTrue(active.all { it in kept })
  }
}
