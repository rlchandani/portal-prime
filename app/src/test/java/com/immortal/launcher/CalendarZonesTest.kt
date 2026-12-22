/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.zone.ZoneRules
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Feed files shaped like real exports (contents invented) and a Portal's view of them. */
internal object CalendarSamples {
  fun file(path: String) = listOf(File(path), File("app/$path")).first { it.exists() }
  /** With the CRLF line ends the services send, whatever Git made of them. */
  fun feed(name: String) = file("src/test/resources/calendar/$name.ics").readText().replace("\r\n", "\n").replace("\n", "\r\n")

  /** A Portal whose own data is the JDK's, with the shipped assets over it. */
  val portal: ZoneTimes = ZoneTimes.open(object : DeviceZones {
    override val version = "2020d"
    override val ids = TimeZone.getAvailableIDs().toSet()
    override fun rules(id: String): ZoneRules? = runCatching { ZoneId.of(id).rules }.getOrNull()
  }, report = { m, e -> throw AssertionError(m, e) }, windows = { file("src/main/assets/tz/windows-zones.tsv").readBytes() }) {
    file("src/main/assets/tz/tzdata").readBytes()
  }

  fun events(ics: String, now: String, zones: ZoneTimes? = portal, days: Int = 60) =
      CalendarFeed.parse(ics, Instant.parse(now).toEpochMilli(), days, zones)

  /** Starts by title, as UTC. */
  fun starts(ics: String, now: String, title: String, zones: ZoneTimes? = portal): List<String> =
      events(ics, now, zones).filter { it.title == title }.map { Instant.ofEpochMilli(it.startMillis).toString() }
}

class CalendarZonesTest {
  private val home = TimeZone.getDefault()
  @Before fun portalInNewYork() = TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
  @After fun restore() = TimeZone.setDefault(home)

  private val now = "2026-10-01T00:00:00Z"

  /** One event at 09:00 on 5 October 2026 (or [day]) in [tzid], with [head] before it; its start in UTC. */
  private fun start(tzid: String, head: String = "", day: String = "20261005", zones: ZoneTimes? = CalendarSamples.portal) =
      CalendarSamples.starts("BEGIN:VCALENDAR\n${head}BEGIN:VEVENT\nSUMMARY:E\nDTSTART;TZID=$tzid:${day}T090000\nEND:VEVENT\nEND:VCALENDAR\n",
          now, "E", zones).single()

  // --- what works today stays ---

  @Test fun googleAndICloudFeedsGiveExactlyWhatTheyGaveBefore() {
    // Written by the feed reader as it was before Outlook names, quoted parameters and exceptions (8e80d4c2).
    val sections = CalendarSamples.file("src/test/resources/calendar/google-icloud-expected.txt").readText().trim().split("# ").drop(1)
    assertEquals(12, sections.size)
    for (section in sections) {
      val lines = section.trim().lines()
      val (portal, feed, at) = lines.first().split(' ')
      TimeZone.setDefault(TimeZone.getTimeZone(portal))
      for (zones in listOf(null, CalendarSamples.portal)) {
        assertEquals(lines.first(), lines.drop(1), CalendarSamples.events(CalendarSamples.feed(feed), at, zones).map {
          "${Instant.ofEpochMilli(it.startMillis)} ${Instant.ofEpochMilli(it.endMillis)} ${if (it.allDay) "day" else "time"} ${it.title} @ ${it.location}"
        })
      }
    }
  }

  // --- Outlook and Exchange ---

  @Test fun anOutlookFeedShowsItsWindowsZonesAtTheRightHour() {
    val ics = CalendarSamples.feed("outlook-com")
    // Berlin leaves summer time on 25 October, the US on 1 November.
    assertEquals(listOf("2026-10-26T09:00:00Z"), CalendarSamples.starts(ics, now, "Berlin review"))
    assertEquals(listOf("2026-10-27T15:00:00Z"), CalendarSamples.starts(ics, now, "UTC call"))
    assertEquals(listOf("2026-10-20T21:00:00Z"), CalendarSamples.starts(ics, now, "Weekly stand-up (moved)"))
    val weekly = CalendarSamples.starts(ics, now, "Weekly stand-up")
    assertEquals("2026-10-05T16:00:00Z", weekly.first())
    assertTrue("2026-10-12T16:00:00Z" !in weekly)
    assertEquals(listOf("2026-10-26T16:00:00Z", "2026-11-02T17:00:00Z"), weekly.filter { it in "2026-10-26".."2026-11-03" })
    assertEquals("the last one is exactly at UNTIL", "2026-11-30T17:00:00Z", CalendarSamples.starts(ics, "2026-11-01T00:00:00Z", "Weekly stand-up").last())
    assertEquals("Room 4: North", CalendarSamples.events(ics, now).first { it.title == "Berlin review" }.location)
  }

  @Test fun anExchangeFeedWithItsOwnZoneUsesThatZonesRules() {
    // +04:30 until 25 October, then +03:30: no zone anywhere is called this or keeps these hours.
    assertEquals(listOf("2026-10-19T05:30:00Z", "2026-10-26T06:30:00Z", "2026-11-09T06:30:00Z"),
        CalendarSamples.starts(CalendarSamples.feed("exchange"), now, "Factory sync"))
    assertEquals("2026-10-28T20:00:00Z", CalendarSamples.starts(CalendarSamples.feed("exchange"), now, "Budget").first())
  }

  @Test fun everyWindowsZoneHasRules() {
    val table = ZoneTimes.windowsNames(CalendarSamples.file("src/main/assets/tz/windows-zones.tsv").readText())
    assertEquals(142, table.size)
    table.forEach { (windows, iana) ->
      assertNotNull(windows, CalendarSamples.portal.rules(iana))
      assertEquals(windows, start(iana), start(windows))
    }
    assertEquals("America/Los_Angeles", CalendarSamples.portal.windowsZone("Pacific Standard Time"))
    assertEquals("Europe/London", CalendarSamples.portal.windowsZone("GMT Standard Time"))
    assertNull(CalendarSamples.portal.windowsZone("America/Los_Angeles"))
  }

  // --- the order names are tried in ---

  private fun block(id: String, extra: String = "", offset: String = "+0900") =
      "BEGIN:VTIMEZONE\nTZID:$id\n${extra}BEGIN:STANDARD\nDTSTART:16010101T000000\nTZOFFSETFROM:$offset\nTZOFFSETTO:$offset\nEND:STANDARD\nEND:VTIMEZONE\n"

  @Test fun aKnownNameWinsOverTheFeedsOwnRules() {
    assertEquals("2026-10-05T07:00:00Z", start("Europe/Paris", block("Europe/Paris")))
    assertEquals("2026-10-05T07:00:00Z", start("Romance Standard Time", block("Romance Standard Time")))
    assertEquals("2026-10-05T07:00:00Z", start("Office", block("Office", "X-LIC-LOCATION:Europe/Paris\n")))
    assertEquals("2026-10-05T07:00:00Z", start("/example.org/20050809_1/Europe/Paris",
        block("/example.org/20050809_1/Europe/Paris", "X-LIC-LOCATION:Europe/Paris\n")))
    // GMT's own names still mean GMT.
    listOf("GMT", "UTC", "Etc/GMT", "GMT0").forEach { assertEquals(it, "2026-10-05T09:00:00Z", start(it)) }
    assertEquals("2026-10-05T07:00:00Z", start("\"GMT+02:00\""))
    assertEquals("2026-10-05T07:00:00Z", start("\"UTC+02:00\""))
  }

  @Test fun elseItsRulesThenTheCalendarsZone() {
    assertEquals("2026-10-05T00:00:00Z", start("Office", block("Office")))
    assertEquals("2026-10-05T00:00:00Z", start("Office", block("Office", "X-LIC-LOCATION:Mars/Base\n")))
    val calendar = "X-WR-TIMEZONE:Europe/Paris\n"
    assertEquals("2026-10-05T07:00:00Z", start("Office", calendar))
    assertEquals("2026-10-05T07:00:00Z", start("Office", "X-WR-TIMEZONE:Romance Standard Time\n"))
    assertEquals("2026-10-05T07:00:00Z", start("Office", calendar + block("Office", offset = "nonsense")))
  }

  @Test fun whenNothingHelpsItIsThePortalsOwnZoneNotGmt() {
    listOf("Office", "Mars/Base", "", "gmt standard time").forEach { assertEquals(it, "2026-10-05T13:00:00Z", start(it)) }
    assertEquals("2026-10-05T13:00:00Z", start("Office", block("Office", offset = "nonsense") + "X-WR-TIMEZONE:Mars/Base\n"))
    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
    assertEquals("2026-10-05T00:00:00Z", start("Office"))
  }

  // --- a VTIMEZONE's own rules ---

  private fun rules(vararg parts: String): ZoneRules? = CalendarZoneBlock.all(
      listOf("BEGIN:VTIMEZONE", "TZID:X") + parts.flatMap { it.lines() } + "END:VTIMEZONE", CalendarWork {}).getValue("X").rules(CalendarWork {})
  private fun part(kind: String, start: String, from: String, to: String, more: String = "") =
      "BEGIN:$kind\nDTSTART:$start\nTZOFFSETFROM:$from\nTZOFFSETTO:$to\n" + (if (more.isEmpty()) "" else "$more\n") + "END:$kind"
  private fun ZoneRules.hours(at: String) = getOffset(Instant.parse(at)).totalSeconds / 3600.0

  @Test fun aBlocksRulesMatchTheRealZonesTheyDescribe() {
    val written = mapOf(
        "America/New_York" to rules(part("DAYLIGHT", "19700308T020000", "-0500", "-0400", "RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=2SU"),
            part("STANDARD", "19701101T020000", "-0400", "-0500", "RRULE:FREQ=YEARLY;BYMONTH=11;BYDAY=1SU")),
        // The same rule as "Sundays from the 25th", an older way to say it.
        "Europe/London" to rules(part("DAYLIGHT", "19810329T010000", "+0000", "+0100", "RRULE:FREQ=YEARLY;BYDAY=SU;BYMONTHDAY=25,26,27,28,29,30,31;BYMONTH=3"),
            part("STANDARD", "19961027T010000", "+0100", "+0000", "RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=10")),
        "Australia/Sydney" to rules(part("STANDARD", "16010101T030000", "+1100", "+1000", "RRULE:FREQ=YEARLY;INTERVAL=1;BYDAY=1SU;BYMONTH=4"),
            part("DAYLIGHT", "16010101T020000", "+1000", "+1100", "RRULE:FREQ=YEARLY;INTERVAL=1;BYDAY=1SU;BYMONTH=10")))
    written.forEach { (id, rules) ->
      val real = ZoneId.of(id).rules
      generateSequence(LocalDateTime.of(2020, 1, 1, 0, 30)) { it.plusHours(7) }.takeWhile { it.year < 2036 }.forEach {
        val at = it.toInstant(ZoneOffset.UTC)
        assertEquals("$id at $at", real.getOffset(at), rules!!.getOffset(at))
      }
    }
  }

  @Test fun rdatesUntilAndCountAreUnderstood() {
    // iCloud and Google list a zone's past one change at a time.
    val dated = rules(part("STANDARD", "20200101T000000", "+0200", "+0300", "RDATE:20210601T000000,20230601T000000\nRDATE;VALUE=DATE-TIME:20250601T000000"),
        part("DAYLIGHT", "20210101T000000", "+0300", "+0400", "RDATE:20220101T000000\nRDATE:20240101T000000"))!!
    assertEquals(listOf(2.0, 3.0, 4.0, 3.0, 4.0, 3.0, 4.0, 3.0), listOf("2019-07-01", "2020-07-01", "2021-03-01", "2021-07-01", "2022-07-01",
        "2023-07-01", "2024-07-01", "2026-07-01").map { dated.hours("${it}T00:00:00Z") })
    fun summers(end: String) = rules(part("DAYLIGHT", "20200329T020000", "+0100", "+0200", "RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU;$end"),
        part("STANDARD", "19701025T030000", "+0200", "+0100", "RRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU"))!!
    listOf("UNTIL=20220327T010000Z", "UNTIL=20220327", "COUNT=3").forEach {
      assertEquals(it, listOf(2.0, 1.0), listOf("2022-07-01", "2023-07-01").map { day -> summers(it).hours("${day}T00:00:00Z") })
    }
  }

  @Test fun aBlockThatCannotBeUnderstoodGivesNoRulesInsteadOfWrongOnes() {
    val ok = part("STANDARD", "19700101T000000", "+0100", "+0100")
    assertNotNull(rules(ok))
    assertNull(rules())
    listOf("RRULE:FREQ=MONTHLY;BYDAY=1SU", "RRULE:FREQ=YEARLY;BYWEEKNO=20", "RRULE:FREQ=YEARLY;BYDAY=1XX;BYMONTH=3", "RRULE:FREQ=YEARLY;BYDAY=20MO",
        "RRULE:FREQ=YEARLY;INTERVAL=0", "RRULE:FREQ=YEARLY;BYMONTH=13", "RDATE:soon", "RDATE:" + (1..3000).joinToString(",") { "%04d0101T000000".format(it) }).forEach {
      assertNull(it.take(60), rules(ok, part("DAYLIGHT", "20200101T000000", "+0100", "+0200", it)))
    }
    assertNull(rules(part("STANDARD", "19700101T000000", "+0100", "+9900")))
    assertNull(rules("BEGIN:STANDARD\nTZOFFSETTO:+0100\nEND:STANDARD"))
  }

  @Test fun aBlockThatAsksForTooMuchIsRefusedQuicklyAndCostsOnlyItself() {
    val many = { n: Int, text: (Int) -> String -> (1..n).joinToString(",", transform = text) }
    val endless = "20200101T000000"
    val hostile = mapOf(
        "every day of every month" to listOf("RRULE:FREQ=YEARLY;BYMONTH=${many(12) { "$it" }};BYMONTHDAY=${many(31) { "$it" }}"),
        "a million months" to listOf("RRULE:FREQ=YEARLY;BYMONTH=${many(1_000_000) { "3" }};BYDAY=SU"),
        "a million weekdays" to listOf("RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=${many(1_000_000) { "1SU" }}"),
        "month 0" to listOf("RRULE:FREQ=YEARLY;BYMONTH=0"), "day 0" to listOf("RRULE:FREQ=YEARLY;BYMONTHDAY=0"), "day 32" to listOf("RRULE:FREQ=YEARLY;BYMONTHDAY=32"),
        "a huge count" to listOf("RRULE:FREQ=YEARLY;COUNT=2000000000"), "a negative step" to listOf("RRULE:FREQ=YEARLY;INTERVAL=-1"),
        "a number too long to read" to listOf("RRULE:FREQ=YEARLY;COUNT=99999999999999999999"),
        "a million dates" to listOf("RDATE:" + many(1_000_000) { "20210101T000000" }),
        "a million date lines" to List(4_000) { "RDATE:" + many(250) { "20210101T000000" } })
    hostile.forEach { (what, lines) ->
      val block = "BEGIN:VTIMEZONE\nTZID:Bad\n" + part("STANDARD", endless, "+0000", "+0900", lines.joinToString("\n")) + "\nEND:VTIMEZONE\n"
      val started = System.nanoTime()
      // Read as any zone nobody knows, with a good block and the rest of the calendar intact.
      assertEquals(what, "2026-10-05T13:00:00Z", start("Bad", block + block("Office")))
      assertEquals(what, "2026-10-05T00:00:00Z", start("Office", block + block("Office")))
      assertTrue("$what took too long", System.nanoTime() - started < 3_000_000_000L)
    }
    // A day in a rule's list twice is one day.
    val twice = rules(part("DAYLIGHT", "20200301T020000", "+0000", "+0100", "RRULE:FREQ=YEARLY;BYMONTH=3,3;BYDAY=1SU,1SU"),
        part("STANDARD", "20201001T020000", "+0100", "+0000", "RRULE:FREQ=YEARLY;BYMONTH=10;BYMONTHDAY=1,1"))!!
    assertEquals(listOf(1.0, 0.0), listOf("2026-07-01", "2026-12-01").map { twice.hours("${it}T00:00:00Z") })
  }

  @Test fun tooManyPartsLinesOrBlocksAreLeftOut() {
    val parts = List(501) { part("STANDARD", "20200101T000000", "+0000", "+0900") }.joinToString("\n")
    assertEquals("2026-10-05T13:00:00Z", start("Bad", "BEGIN:VTIMEZONE\nTZID:Bad\n$parts\nEND:VTIMEZONE\n"))
    val long = "BEGIN:VTIMEZONE\nTZID:Bad\n" + "X-NOTE:x\n".repeat(6_000) + part("STANDARD", "20200101T000000", "+0000", "+0900") + "\nEND:VTIMEZONE\n"
    assertEquals("2026-10-05T13:00:00Z", start("Bad", long))
    val blocks = (1..600).joinToString("") { block("Z$it") }
    assertEquals("2026-10-05T00:00:00Z", start("Z500", blocks))
    assertEquals("2026-10-05T13:00:00Z", start("Z501", blocks))
  }
}
