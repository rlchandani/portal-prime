/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Monthly and yearly rules through the real parser. Every expected date is from a paper calendar, not from the code. */
class CalendarRepeatDaysTest {
  private val home = TimeZone.getDefault()

  @Before fun portalInUtc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  @After fun restore() = TimeZone.setDefault(home)

  private fun ms(iso: String): Long = Instant.parse(iso).toEpochMilli()

  private fun starts(from: String, rule: String, now: String, days: Int, zone: String? = null, more: String = ""): List<String> {
    val start = if (zone == null) "DTSTART:$from" else "DTSTART;TZID=$zone:$from"
    val ics = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:E\n$start\nRRULE:$rule\n${more}END:VEVENT\nEND:VCALENDAR\n"
    return CalendarFeed.parse(ics, ms(now), days).map { Instant.ofEpochMilli(it.startMillis).toString() }
  }

  /** The dates of a series at 09:00 UTC, each checked to be at that hour. */
  private fun dates(from: String, rule: String, now: String, days: Int, more: String = ""): List<String> =
      starts("${from}T090000Z", rule, "${now}T00:00:00Z", days, more = more).map {
        assertTrue(it, it.endsWith("T09:00:00Z"))
        it.take(10)
      }

  // --- monthly ---

  @Test fun theSecondTuesdayIsNotTheThirteenth() =
      assertEquals(listOf("2026-10-13", "2026-11-10", "2026-12-08", "2027-01-12"),
          dates("20261013", "FREQ=MONTHLY;BYDAY=2TU", "2026-10-01", 120))

  @Test fun theLastFriday() =
      assertEquals(listOf("2026-10-30", "2026-11-27", "2026-12-25", "2027-01-29"),
          dates("20261030", "FREQ=MONTHLY;BYDAY=-1FR", "2026-10-01", 125))

  @Test fun theFirstMondayOfEverySecondMonth() {
    val expected = listOf("2026-10-05", "2026-12-07", "2027-02-01")
    assertEquals(expected, dates("20261005", "FREQ=MONTHLY;INTERVAL=2;BYDAY=1MO", "2026-10-01", 150))
    // The same months when the series began long ago.
    assertEquals(expected, dates("20200203", "FREQ=MONTHLY;INTERVAL=2;BYDAY=1MO", "2026-10-01", 150))
  }

  @Test fun theLastWeekdayOfTheMonth() =
      assertEquals(listOf("2026-10-30", "2026-11-30", "2026-12-31", "2027-01-29"),
          dates("20261030", "FREQ=MONTHLY;BYDAY=MO,TU,WE,TH,FR;BYSETPOS=-1", "2026-10-01", 125))

  @Test fun everyMondayOfTheMonthAndTwoNumberedOnes() {
    assertEquals(listOf("2026-11-02", "2026-11-09", "2026-11-16", "2026-11-23", "2026-11-30"),
        dates("20261102", "FREQ=MONTHLY;BYDAY=MO", "2026-11-01", 30))
    assertEquals(listOf("2026-11-05", "2026-11-19"), dates("20261105", "FREQ=MONTHLY;BYDAY=3TH,1TH", "2026-11-01", 30))
  }

  @Test fun fridayTheThirteenth() =
      assertEquals(listOf("2026-02-13", "2026-03-13", "2026-11-13"),
          dates("20260213", "FREQ=MONTHLY;BYDAY=FR;BYMONTHDAY=13", "2026-01-01", 364))

  @Test fun namedDaysOfTheMonth() {
    assertEquals(listOf("2026-10-01", "2026-10-15", "2026-11-01", "2026-11-15"),
        dates("20261001", "FREQ=MONTHLY;BYMONTHDAY=15,1", "2026-10-01", 60))
    assertEquals("months without a 31st are skipped", listOf("2026-10-31", "2026-12-31", "2027-01-31"),
        dates("20261031", "FREQ=MONTHLY;BYMONTHDAY=31", "2026-10-01", 150))
    assertEquals("the last day of each", listOf("2027-12-31", "2028-01-31", "2028-02-29", "2028-03-31"),
        dates("20271231", "FREQ=MONTHLY;BYMONTHDAY=-1", "2027-12-01", 130))
    assertEquals("only in the summer", listOf("2026-06-10", "2026-07-10", "2027-06-10"),
        dates("20260610", "FREQ=MONTHLY;BYMONTH=6,7;BYMONTHDAY=10", "2026-06-01", 380))
  }

  @Test fun aSeriesThatBeganOnThe31stComesBackToIt() =
      assertEquals(listOf("2026-01-31", "2026-03-31", "2026-05-31"), dates("20260131", "FREQ=MONTHLY", "2026-01-01", 160))

  // --- yearly ---

  @Test fun thanksgivingIsTheFourthThursdayOfNovember() =
      assertEquals(listOf("2025-11-27", "2026-11-26", "2027-11-25"),
          dates("20251127", "FREQ=YEARLY;BYMONTH=11;BYDAY=4TH", "2025-11-01", 760))

  @Test fun aLeapDayComesBackInLeapYearsOnly() {
    val expected = listOf("2024-02-29", "2028-02-29")
    assertEquals(expected, dates("20240229", "FREQ=YEARLY", "2024-01-01", 1600))
    assertEquals(expected, dates("20240229", "FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=29", "2024-01-01", 1600))
  }

  @Test fun severalMonthsAndDaysCountedInTheWholeYear() {
    assertEquals(listOf("2026-03-15", "2026-09-15", "2027-03-15"), dates("20260315", "FREQ=YEARLY;BYMONTH=9,3", "2026-01-01", 450))
    assertEquals("the last Friday of the year", listOf("2026-12-25", "2027-12-31"),
        dates("20261225", "FREQ=YEARLY;BYDAY=-1FR", "2026-12-01", 400))
    assertEquals("the 20th Monday", listOf("2026-05-18", "2027-05-17"), dates("20260518", "FREQ=YEARLY;BYDAY=20MO", "2026-01-01", 550))
  }

  // --- ends and exceptions ---

  @Test fun aCountIncludesEveryDaySinceTheStart() {
    // January 2020 is the first, so January, February and March 2026 are 73, 74 and 75.
    fun series(count: Int): List<String> = dates("20200114", "FREQ=MONTHLY;BYDAY=2TU;COUNT=$count", "2026-01-01", 200)
    assertEquals(listOf("2026-01-13", "2026-02-10", "2026-03-10"), series(75))
    assertEquals(listOf("2026-01-13"), series(73))
    assertEquals(emptyList<String>(), series(72))
  }

  @Test fun anEndIsKept() {
    fun until(end: String): List<String> = dates("20261013", "FREQ=MONTHLY;BYDAY=2TU;UNTIL=$end", "2026-10-01", 120)
    assertEquals(listOf("2026-10-13", "2026-11-10", "2026-12-08"), until("20261208T090000Z"))
    assertEquals(listOf("2026-10-13", "2026-11-10"), until("20261208T085959Z"))
    assertEquals(listOf("2026-10-13", "2026-11-10", "2026-12-08"), until("20261208"))
  }

  @Test fun aLeftOutDayIsGoneButStillCounted() =
      assertEquals(listOf("2026-10-13", "2026-12-08"),
          dates("20261013", "FREQ=MONTHLY;BYDAY=2TU;COUNT=3", "2026-10-01", 150, more = "EXDATE:20261110T090000Z\n"))

  @Test fun aSeriesFromYearsAgoIsOnTheRightDayToday() =
      assertEquals(listOf("2026-12-08", "2027-01-12"), dates("19940111", "FREQ=MONTHLY;BYDAY=2TU", "2026-12-01", 45))

  @Test fun theFirstEventIsShownEvenWhenItsRuleDoesNotFitIt() =
      assertEquals(listOf("2026-10-07", "2026-10-13", "2026-11-10"),
          dates("20261007", "FREQ=MONTHLY;BYDAY=2TU;COUNT=3", "2026-10-01", 120))

  // --- clocks ---

  /** New York is at UTC-5 in February and from 8 March 2026 at UTC-4. */
  @Test fun theHourStaysTheSameWhenTheClocksChange() {
    val expected = listOf("2026-02-11T00:00:00Z", "2026-03-10T23:00:00Z", "2026-04-14T23:00:00Z")
    val rule = "FREQ=MONTHLY;BYDAY=2TU"
    assertEquals(expected, starts("20260210T190000", rule, "2026-02-01T00:00:00Z", 80, zone = "America/New_York"))
    val named = CalendarNamedZone.expand(ZoneId.of("America/New_York").rules, ms(expected[0]), rule, emptySet(),
        ms("2026-04-20T00:00:00Z"), ms("2026-02-01T00:00:00Z"))
    assertEquals("a zone this Portal doesn't know", expected, named.map { Instant.ofEpochMilli(it).toString() })
  }

  @Test fun anAllDayEventIsOnItsDay() {
    TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
    val ics = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:E\nDTSTART;VALUE=DATE:20261013\nRRULE:FREQ=MONTHLY;BYDAY=2TU\n" +
        "END:VEVENT\nEND:VCALENDAR\n"
    val events = CalendarFeed.parse(ics, ms("2026-10-01T12:00:00Z"), 45)
    // Midnight there: UTC-7 in October, UTC-8 after 1 November.
    assertEquals(listOf("2026-10-13T07:00:00Z", "2026-11-10T08:00:00Z"), events.map { Instant.ofEpochMilli(it.startMillis).toString() })
    assertTrue(events.all { it.allDay })
  }

  // --- what we can't read, and limits ---

  @Test fun aRuleWeCannotReadKeepsTheDayItBeganOn() {
    val asBefore = listOf("2026-10-13", "2026-11-13")
    listOf("BYDAY=XX", "BYDAY=0TU", "BYMONTHDAY=32", "BYMONTHDAY=soon", "BYMONTH=13;BYDAY=2TU", "BYWEEKNO=20;BYDAY=TU").forEach {
      assertEquals(it, asBefore, dates("20261013", "FREQ=MONTHLY;$it", "2026-10-01", 45))
    }
  }

  @Test fun aRuleWithoutAnyDayShowsItsStartOnly() =
      assertEquals(listOf("2026-10-13"), dates("20261013", "FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=31", "2026-10-01", 1500))

  @Test fun aHugeStepEndsAtOnce() =
      listOf("MONTHLY;BYDAY=2TU", "YEARLY;BYMONTH=10;BYDAY=2TU").forEach {
        assertEquals(it, listOf("2026-10-13"), dates("20261013", "FREQ=$it;INTERVAL=${Int.MAX_VALUE}", "2026-10-01", 45))
      }

  @Test fun theWorkLimitStopsACountFromLongAgo() {
    val start = ms("1994-01-11T09:00:00Z")
    val rule = "FREQ=MONTHLY;BYDAY=2TU;COUNT=1000"
    fun expand(work: CalendarWork): List<Long> = CalendarFeed.expandRecurrence(start, rule, emptyList(),
        ms("2026-12-31T00:00:00Z"), ms("2026-12-01T00:00:00Z"), TimeZone.getTimeZone("UTC"), work)
    assertEquals(listOf(ms("2026-12-08T09:00:00Z")), expand(CalendarWork {}))
    val spent = CalendarWork {}
    assertTrue(spent.spend(CalendarWork.Kind.REPEAT_STEPS, CalendarWork.Kind.REPEAT_STEPS.limit))
    assertEquals(emptyList<Long>(), expand(spent))
  }
}
