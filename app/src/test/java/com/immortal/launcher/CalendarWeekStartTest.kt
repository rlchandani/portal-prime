/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.Instant
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Weekly rules with days on both sides of a week's start (WKST, Monday when not given). Expected dates by hand. */
class CalendarWeekStartTest {
  private val home = TimeZone.getDefault()

  @Before fun portalInUtc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  @After fun restore() = TimeZone.setDefault(home)

  private fun starts(start: String, rule: String, now: String, days: Int, more: String = ""): List<String> {
    val ics = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:E\n$start\nRRULE:$rule\n${more}END:VEVENT\nEND:VCALENDAR\n"
    return CalendarFeed.parse(ics, Instant.parse("${now}T00:00:00Z").toEpochMilli(), days)
        .map { Instant.ofEpochMilli(it.startMillis).toString() }
  }

  /** The January 2026 days of a series at 09:00 UTC. */
  private fun january(from: String, rule: String, more: String = ""): List<Int> =
      starts("DTSTART:${from}T090000Z", rule, "2026-01-01", 31, more).map {
        assertEquals("2026-01-", it.take(8))
        assertEquals("T09:00:00Z", it.drop(10))
        it.substring(8, 10).toInt()
      }

  private val weekend = "FREQ=WEEKLY;INTERVAL=2;BYDAY=SA,SU"

  /** 3 January 2026 is a Saturday. */
  @Test fun everyOtherWeekendIsOneWeekend() {
    assertEquals(listOf(3, 4, 17, 18, 31), january("20260103", weekend))
    assertEquals(listOf(3, 4, 17, 18, 31), january("20260103", "$weekend;WKST=MO"))
  }

  @Test fun theRulesOwnWeekStartDecides() {
    assertEquals("Sunday first: the Sunday belongs to the week after", listOf(3, 11, 17, 25, 31), january("20260103", "$weekend;WKST=SU"))
    assertEquals(listOf(3, 4, 17, 18, 31), january("20260103", "$weekend;WKST=SA"))
    assertEquals("unreadable: Monday", listOf(3, 4, 17, 18, 31), january("20260103", "$weekend;WKST=XX"))
  }

  @Test fun threeDaysOfEveryThirdWeek() =
      assertEquals(listOf(5, 7, 11, 26, 28), january("20260105", "FREQ=WEEKLY;INTERVAL=3;BYDAY=SU,MO,WE"))

  @Test fun everyWeekIsTheSameWhateverItsStart() {
    for (start in listOf("", ";WKST=MO", ";WKST=SU", ";WKST=WE")) {
      assertEquals(start, listOf(3, 4, 10, 11, 17, 18, 24, 25, 31), january("20260103", "FREQ=WEEKLY;BYDAY=SU,SA$start"))
      assertEquals(start, listOf(3, 4, 10), january("20260103", "FREQ=WEEKLY;BYDAY=SU,SA;COUNT=3$start"))
    }
  }

  @Test fun countUntilAndExceptionsFollowThatOrder() {
    assertEquals(listOf(3, 4, 17), january("20260103", "$weekend;COUNT=3"))
    assertEquals(listOf(3, 4, 17, 18), january("20260103", "$weekend;UNTIL=20260118T090000Z"))
    assertEquals(listOf(3, 4, 17), january("20260103", "$weekend;COUNT=4", "EXDATE:20260118T090000Z\n"))
  }

  /** 11 January 2020 is a Saturday, 156 times two weeks before 3 January 2026: 312 days of the series lie between. */
  @Test fun aSeriesFromYearsAgoHasTheSameWeekends() {
    assertEquals(listOf(3, 4, 17, 18, 31), january("20200111", weekend))
    assertEquals(listOf(3, 4, 17), january("20200111", "$weekend;COUNT=315"))
    // From the Sunday, the first week has one day only.
    assertEquals(listOf(3, 4, 17), january("20200112", "$weekend;COUNT=314"))
  }

  /** Santiago skips 00:00-01:00 on Sunday 6 September 2026. With weeks from Sunday, that hour stayed for good. */
  @Test fun aWeekThatBeginsAtOneDoesNotShiftTheDaysAfterIt() {
    TimeZone.setDefault(TimeZone.getTimeZone("America/Santiago"))
    val expected = listOf("2026-08-30T04:00:00Z", "2026-08-31T04:00:00Z", "2026-09-06T04:00:00Z", "2026-09-07T03:00:00Z",
        "2026-09-13T03:00:00Z")
    for (start in listOf("", ";WKST=SU")) {
      assertEquals(start, expected, starts("DTSTART;VALUE=DATE:20260830", "FREQ=WEEKLY;BYDAY=SU,MO$start", "2026-08-29", 16))
    }
  }
}
