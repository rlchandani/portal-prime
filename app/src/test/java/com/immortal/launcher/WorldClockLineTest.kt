/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Locks in the world-clock row rendering: time + "City · Weekday" formatted in the zone's OWN time zone, byte-for-byte
 * what a fresh reference [SimpleDateFormat] produces — so replacing the shared-formatter-mutation with per-zone
 * formatters changed nothing visible.
 */
class WorldClockLineTest {
  private val en = Locale.US
  private val now = Date(1_700_000_000_000L) // fixed instant (2023-11-14T22:13:20Z)

  private fun reference(pattern: String, zone: String): String =
      SimpleDateFormat(pattern, en).apply { timeZone = TimeZone.getTimeZone(zone) }.format(now)

  @Test
  fun formats24HourTimeInTheZone() {
    val (time, label) = worldClockLine(now, TimeZone.getTimeZone("America/New_York"), use24 = true, city = "New York", locale = en)
    assertEquals(reference("HH:mm", "America/New_York"), time)
    assertEquals("New York · " + reference("EEEE", "America/New_York"), label)
  }

  @Test
  fun formats12HourTimeInTheZone() {
    val (time, _) = worldClockLine(now, TimeZone.getTimeZone("Asia/Kolkata"), use24 = false, city = "Kolkata", locale = en)
    assertEquals(reference("h:mm a", "Asia/Kolkata"), time)
  }

  @Test
  fun differentZonesGiveDifferentLocalTimes() {
    val tokyo = worldClockLine(now, TimeZone.getTimeZone("Asia/Tokyo"), use24 = true, city = "Tokyo", locale = en).first
    val la = worldClockLine(now, TimeZone.getTimeZone("America/Los_Angeles"), use24 = true, city = "Los Angeles", locale = en).first
    assertNotEquals(tokyo, la)
  }

  @Test
  fun anUnknownZoneShowsNoTimeRatherThanGmt() {
    assertEquals("--:--" to "Mars", worldClockLine(now, null, use24 = true, city = "Mars", locale = en))
  }
}
