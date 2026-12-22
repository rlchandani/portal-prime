/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Test

class CountdownOrderTest {
  private val today = Calendar.getInstance().apply { clear(); set(2026, Calendar.JUNE, 15, 12, 0) }
  private fun event(label: String, month: Int, day: Int, year: Int) = CountdownConfig.Event(label.hashCode().toLong(), label, "A", month, day, year)

  @Test fun soonestFirstAndPastEventsLast() {
    val events = listOf(event("long over", 1, 1, 2026), event("next month", 7, 15, 2026), event("yesterday", 6, 14, 2026),
        event("today", 6, 15, 2026), event("yearly", 6, 20, 0))
    assertEquals(listOf("today", "yearly", "next month", "yesterday", "long over"),
        CountdownConfig.sorted(events, today).map { it.label })
  }
}
