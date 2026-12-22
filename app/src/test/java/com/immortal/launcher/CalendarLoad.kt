/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/** Large made-up feeds. The same arguments always give the same text. */
internal object CalendarLoad {
  private val DAY = DateTimeFormatter.ofPattern("yyyyMMdd")
  private val TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
  private val ZONES = listOf("America/New_York", "America/Los_Angeles", "Europe/London", "Asia/Tokyo")

  /**
   * A busy work account: 5,000 events from 2021 to 2027 (one in eight repeats), about 1,000 EXDATEs and, when [moved],
   * 1,800 moved or cancelled instances.
   */
  fun workCalendar(moved: Boolean): String = buildString {
    val random = Random(5_000)
    append("BEGIN:VCALENDAR\r\nPRODID:-//Example//Work//EN\r\nX-WR-TIMEZONE:America/New_York\r\n")
    fun event(uid: String, vararg lines: String) {
      append("BEGIN:VEVENT\r\n")
      lines.forEach { append(it).append("\r\n") }
      append("DTSTAMP:20260901T000000Z\r\nUID:$uid@example.com\r\nDESCRIPTION:An agenda that is long enough to be folded over\r\n  two lines\\, as they are\r\nEND:VEVENT\r\n")
    }
    repeat(5_000) { n ->
      val date = LocalDate.of(2021, 1, 1).plusDays(random.nextLong(2_500))
      val at = date.atTime(LocalTime.of(8 + random.nextInt(10), 15 * random.nextInt(4)))
      val zone = ZONES[random.nextInt(ZONES.size)]
      if (n % 8 != 0) {
        if (n % 11 == 0) event("e$n", "DTSTART;VALUE=DATE:${DAY.format(date)}", "DTEND;VALUE=DATE:${DAY.format(date.plusDays(1L + n % 3))}", "SUMMARY:Day $n")
        else if (n % 3 == 0) event("e$n", "DTSTART:${TIME.format(at)}Z", "DTEND:${TIME.format(at.plusMinutes(30))}Z", "SUMMARY:Meeting $n")
        else event("e$n", "DTSTART;TZID=$zone:${TIME.format(at)}", "DTEND;TZID=$zone:${TIME.format(at.plusHours(1))}", "SUMMARY:Meeting $n", "LOCATION:Room ${n % 9}\\, North")
        return@repeat
      }
      val weeks = 1L + n % 2
      val exdates = (0 until n / 8 % 4).map { at.plusWeeks(weeks * (7 + 11L * it)) }
      event("e$n", "DTSTART;TZID=$zone:${TIME.format(at)}", "DTEND;TZID=$zone:${TIME.format(at.plusHours(1))}",
          "RRULE:FREQ=WEEKLY;INTERVAL=$weeks" + (if (n % 5 == 0) ";COUNT=150" else if (n % 7 == 0) ";UNTIL=20270101T000000Z" else ""),
          "SUMMARY:Series $n", *exdates.map { "EXDATE;TZID=$zone:${TIME.format(it)}" }.toTypedArray())
      if (moved) repeat(1 + n / 8 % 5) { k ->
        val instance = at.plusWeeks(weeks * (3 + 17L * k))
        event("e$n", "RECURRENCE-ID;TZID=$zone:${TIME.format(instance)}", "DTSTART;TZID=$zone:${TIME.format(instance.plusHours(26))}",
            "DTEND;TZID=$zone:${TIME.format(instance.plusHours(27))}", "SUMMARY:Series $n moved", if (k == 2) "STATUS:CANCELLED" else "STATUS:CONFIRMED")
      }
    }
    append("END:VCALENDAR\r\n")
  }
}
