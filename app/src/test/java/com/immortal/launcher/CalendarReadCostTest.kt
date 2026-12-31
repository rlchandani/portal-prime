/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What reading a calendar costs, before and now. The times are printed ("CALENDAR_READ"), never judged. */
class CalendarReadCostTest {
  private val home = TimeZone.getDefault()
  @Before fun portalInNewYork() = TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
  @After fun restore() = TimeZone.setDefault(home)

  private val now = Instant.parse("2026-10-01T00:00:00Z").toEpochMilli()

  private fun nanos(read: () -> List<CalendarFeed.Event>): Long {
    val from = System.nanoTime()
    val events = read()
    val took = System.nanoTime() - from
    assertTrue("something was read", events.isNotEmpty())
    return took
  }

  private fun median(nanos: List<Long>): Double = nanos.sorted().let { (it[it.size / 2 - 1] + it[it.size / 2]) / 2 / 1_000_000.0 }

  @Test fun readingTwoThousandAppointments() {
    val ics = feed(APPOINTMENTS)
    val before = { CalendarReadBefore.parse(ics, now, 45, CalendarSamples.portal) }
    val today = { CalendarFeed.parse(ics, now, 45, CalendarSamples.portal) }
    repeat(10) { nanos(before); nanos(today) } // Compile the code first.

    CalendarReadBefore.formatters = 0
    assertEquals(before(), today())
    val formatters = CalendarReadBefore.formatters
    // One in five is all day: one formatter for each of its two dates, and two for each time of the others.
    assertEquals(APPOINTMENTS / 5 * 2 + APPOINTMENTS / 5 * 4 * 4, formatters)

    val old = ArrayList<Long>()
    val new = ArrayList<Long>()
    // Old, new, new, old: neither always comes first.
    repeat(READS / 2) {
      old += nanos(before)
      new += nanos(today)
      new += nanos(today)
      old += nanos(before)
    }
    assertEquals(READS to READS, old.size to new.size)
    println("CALENDAR_READ appointments=$APPOINTMENTS reads=$READS " +
        "old_median_ms=%.2f new_median_ms=%.2f ".format(Locale.US, median(old), median(new)) +
        "old_formatters=$formatters new_makes_formatters=${makesFormatters()}")
  }

  @Test fun readingADateMakesNoFormatter() = assertFalse(makesFormatters())

  companion object {
    private const val APPOINTMENTS = 2_000
    private const val READS = 20
    private val DAY = DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT)

    /** Whether the compiled [CalendarFeed] refers to the formatter class at all. */
    fun makesFormatters(): Boolean {
      val code = requireNotNull(CalendarFeed::class.java.getResourceAsStream("CalendarFeed.class")) { "no class file" }.use { it.readBytes() }
      return "java/text/SimpleDateFormat" in String(code, Charsets.ISO_8859_1)
    }

    /** [size] made-up appointments, two days apart and mostly over: all day, in UTC, in two named zones and in none. */
    fun feed(size: Int): String = buildString {
      append("BEGIN:VCALENDAR\r\n")
      val last = LocalDate.of(2026, 12, 31)
      for (i in 0 until size) {
        val date = last.minusDays(2L * i)
        val day = date.format(DAY)
        val hour = "%02d".format(Locale.US, 8 + i % 10)
        append("BEGIN:VEVENT\r\nUID:made-up-$i\r\nSUMMARY:Appointment $i\r\nLOCATION:Room ${i % 7}\r\n")
        when (i % 5) {
          0 -> append("DTSTART;VALUE=DATE:$day\r\nDTEND;VALUE=DATE:${date.plusDays(1).format(DAY)}\r\n")
          1 -> append("DTSTART:${day}T${hour}0000Z\r\nDTEND:${day}T${hour}4500Z\r\n")
          2 -> append("DTSTART:${day}T${hour}1500\r\nDTEND:${day}T${hour}4500\r\n")
          3 -> append("DTSTART;TZID=Europe/Berlin:${day}T${hour}0000\r\nDTEND;TZID=Europe/Berlin:${day}T${hour}3000\r\n")
          else -> append("DTSTART;TZID=America/New_York:${day}T${hour}0000\r\nDTEND;TZID=America/New_York:${day}T${hour}3000\r\n")
        }
        append("END:VEVENT\r\n")
      }
      append("END:VCALENDAR\r\n")
    }
  }
}
