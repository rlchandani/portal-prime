/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.security.MessageDigest
import java.time.Instant
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What a large, broken or hostile feed may cost: work grows with its size, not with its square, and has an end. */
class CalendarLoadTest {
  private val home = TimeZone.getDefault()
  @Before fun portalInNewYork() = TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
  @After fun restore() = TimeZone.setDefault(home)

  private val now = "2026-10-01T00:00:00Z"
  private fun calendar(vararg parts: String) = "BEGIN:VCALENDAR\n" + parts.joinToString("") + "END:VCALENDAR\n"
  private fun event(vararg lines: String) = "BEGIN:VEVENT\n" + lines.joinToString("\n") + "\nEND:VEVENT\n"
  private fun times(n: Int, part: (Int) -> String) = (0 until n).joinToString("", transform = part)
  private fun parse(ics: String, report: (String) -> Unit = {}) =
      CalendarFeed.parse(ics, Instant.parse(now).toEpochMilli(), 45, CalendarSamples.portal, report)

  @Test fun aRealSizedWorkCalendarGivesWhatItGaveBefore() {
    val feeds = listOf(false, true).associateWith(CalendarLoad::workCalendar)
    val rows = CalendarSamples.file("src/test/resources/calendar/work-calendar-expected.txt").readLines().drop(1)
    assertEquals(16, rows.size)
    for (row in rows) {
      val (portal, at, moved, count, digest) = row.split(' ')
      TimeZone.setDefault(TimeZone.getTimeZone(portal))
      val reports = ArrayList<String>()
      val events = CalendarFeed.parse(feeds.getValue(moved.toBoolean()), Instant.parse(at).toEpochMilli(), 45, CalendarSamples.portal) { reports += it }
      val text = events.joinToString("\n") { "${it.startMillis} ${it.endMillis} ${it.allDay} ${it.title} ${it.location}" }
      assertEquals(row, count.toInt() to digest,
          events.size to MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) })
      assertEquals("a real calendar is nowhere near a limit", emptyList<String>(), reports)
    }
  }

  private val cpu = java.lang.management.ManagementFactory.getThreadMXBean()

  /** This thread's own work, best of three: on a busy machine the time spent waiting for a turn doesn't count. */
  private fun nanos(ics: String): Long =
      (1..3).minOf { val from = cpu.currentThreadCpuTime; parse(ics); cpu.currentThreadCpuTime - from }

  @Test fun everyWorstShapeCostsInProportionToItsSize() {
    val series = "RRULE:FREQ=WEEKLY;BYDAY=MO"
    val dates = { n: Int -> (0 until n).joinToString(",") { "2026%02d%02dT090000".format(1 + it % 12, 1 + it % 28) } }
    val shapes = mapOf<String, Pair<Int, (Int) -> String>>(
        "many series and many exceptions with one UID" to (600 to { n ->
          calendar(times(n) { event("UID:one", "SUMMARY:S", "DTSTART:20260105T090000", series) },
              times(n) { event("UID:one", "SUMMARY:M", "RECURRENCE-ID:2026%02d%02dT090000".format(1 + it % 12, 1 + it % 28), "DTSTART:20261020T120000") }) }),
        "single events sharing a UID with many exceptions" to (1_000 to { n ->
          calendar(times(n) { event("UID:one", "SUMMARY:S", "DTSTART:20261005T090000") },
              times(n) { event("UID:one", "SUMMARY:M", "RECURRENCE-ID:20261005T090000", "DTSTART:20261020T120000") }) }),
        "one series with many excluded dates" to (3_000 to { n -> calendar(event("UID:one", "SUMMARY:S", "DTSTART:20260105T090000", series, "EXDATE:" + dates(n))) }),
        "many zone blocks, each used" to (100 to { n ->
          calendar(times(n) { "BEGIN:VTIMEZONE\nTZID:Z$it\nBEGIN:STANDARD\nDTSTART:16010101T000000\nTZOFFSETFROM:+0100\nTZOFFSETTO:+0200\n" +
              "RRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU\nEND:STANDARD\nEND:VTIMEZONE\n" },
              times(n * 5) { event("UID:u$it", "SUMMARY:S", "DTSTART;TZID=Z${it % n}:20261005T090000", series) }) }),
        "many names nobody knows" to (2_000 to { n -> calendar(times(n) { event("UID:u$it", "SUMMARY:S", "DTSTART;TZID=Nowhere $it:20261005T090000") }) }),
        "one line folded many times" to (100_000 to { n -> calendar(event("UID:one", "DTSTART:20261005T090000", "SUMMARY:S" + "\n x".repeat(n))) }),
        "one deep rule list" to (50_000 to { n -> calendar(event("UID:one", "SUMMARY:S", "DTSTART:20260105T090000", "RRULE:FREQ=WEEKLY;BYDAY=" + "MO,".repeat(n) + "TU")) }),
        "blocks and events that never end" to (20_000 to { n -> calendar("BEGIN:VTIMEZONE\n".repeat(n), "BEGIN:VEVENT\n".repeat(n)) }))
    parse(CalendarLoad.workCalendar(true)) // Compile the code first.
    shapes.forEach { (what, shape) ->
      val (size, make) = shape
      nanos(make(size))
      val cost = listOf(1, 2, 4).map { nanos(make(size * it)) }
      println("$what: ${cost.map { it / 1_000_000 }} ms")
      // Four times the feed is about four times the work; squared it would be sixteen. Below 20 ms it is all noise.
      assertTrue("$what: $cost", cost[2] < 20_000_000 || cost[2] < cost[0] * 9)
      assertTrue("$what: $cost", cost[2] < 5_000_000_000)
    }
  }

  @Test fun overALimitWhatWasReadStaysAndOnlyACountIsLogged() {
    val reports = ArrayList<String>()
    val soon = event("UID:soon", "SUMMARY:Soon", "DTSTART:20261002T090000")
    // The nearest dates are kept, wherever they are in the feed.
    val events = parse(calendar(times(60_000) { event("SUMMARY:Secret", "DTSTART:20350105T090000") }, soon)) { reports += it }
    assertEquals(listOf("Soon"), events.map { it.title })
    assertEquals(listOf("feed over its limits; left out EVENTS 10001"), reports)

    reports.clear()
    val dates = "EXDATE:" + (1..60_000).joinToString(",") { "20300101T090000" }
    assertEquals(listOf("Soon"), parse(calendar(event("UID:s", "SUMMARY:Secret", "DTSTART:20200101T090000", "RRULE:FREQ=YEARLY;COUNT=2", dates), soon)) { reports += it }.map { it.title })
    assertTrue(reports.toString(), reports.single().startsWith("feed over its limits; left out EXCLUSIONS"))
  }

  @Test fun endlessSeriesRunOutOfStepsNotOfTime() {
    val reports = ArrayList<String>()
    val old = times(30_000) { event("UID:u$it", "SUMMARY:Old", "DTSTART:19700101T090000", "DTEND:20261001T100000", "RRULE:FREQ=DAILY") }
    val from = System.nanoTime()
    val events = parse(calendar(event("UID:soon", "SUMMARY:Soon", "DTSTART:20200102T090000", "RRULE:FREQ=WEEKLY"), old,
        event("SUMMARY:Last", "DTSTART:19700101T080000", "DTEND:20261003T100000"))) { reports += it }
    assertTrue("took ${(System.nanoTime() - from) / 1_000_000} ms", System.nanoTime() - from < 20_000_000_000)
    assertTrue(events.any { it.title == "Last" }) // A single event costs no steps.
    assertTrue(reports.single(), "REPEAT_STEPS" in reports.single())
  }
}
