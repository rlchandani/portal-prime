/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.zone.ZoneRules
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Feed events in a named zone follow current rules where the device's are out of date, and nothing else moves: the
 * original path (no [ZoneTimes]) is the reference throughout.
 */
class CalendarNamedZoneTest {
  private val bundle = TzdataBundle(
      listOf(File("src/main/assets/tz/tzdata"), File("app/src/main/assets/tz/tzdata")).first { it.exists() }.readBytes())
  private val home = TimeZone.getDefault()

  @Before fun portalInLosAngeles() = TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
  @After fun restore() = TimeZone.setDefault(home)

  private class Device(override val ids: Set<String>, private val find: (String) -> ZoneRules?) : DeviceZones {
    override val version = "2020d"
    override fun rules(id: String) = find(id)
  }

  /** The JDK's own rules, standing in for a device whose data is as old as "2020d" says. */
  private val jdk = ZoneTimes(Device(TimeZone.getAvailableIDs().toSet()) { runCatching { ZoneId.of(it).rules }.getOrNull() }, bundle)
  /** A device that knows no zone at all, so every one goes through the new path. */
  private val everyZoneNew = ZoneTimes(Device(emptySet()) { null }, bundle)
  /** What 2020d says about places that changed their clocks since. */
  private fun old(vararg zones: Pair<String, Int>) = zones.toMap().let { hours ->
    ZoneTimes(Device(hours.keys) { id -> hours[id]?.let { ZoneOffset.ofHours(it).rules } }, bundle)
  }

  private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()
  private fun feed(vararg events: String) =
      "BEGIN:VCALENDAR\n" + events.joinToString("") { "BEGIN:VEVENT\nSUMMARY:E\n$it\nEND:VEVENT\n" } + "END:VCALENDAR\n"
  private fun timed(zone: String, start: String, end: String, more: String = "") =
      "DTSTART;TZID=$zone:$start\nDTEND;TZID=$zone:$end" + if (more.isEmpty()) "" else "\n$more"
  private fun starts(ics: String, now: String, zones: ZoneTimes?, days: Int = 45) =
      CalendarFeed.parse(ics, ms(now), days, zones).map { Instant.ofEpochMilli(it.startMillis).toString() }

  // --- nothing else moves ---

  /** Single events through 2024-2030 at two times of day, and each kind of repeat with its ends and exceptions. */
  private fun everything(zone: String): String {
    val day = DateTimeFormatter.BASIC_ISO_DATE
    val singles = generateSequence(LocalDate.of(2024, 1, 3)) { it.plusDays(47) }.takeWhile { it.year <= 2030 }.flatMap {
      val d = day.format(it)
      sequenceOf(timed(zone, "${d}T090000", "${d}T103000"), timed(zone, "${d}T154500", "${d}T160000"))
    }.toList()
    return feed(*singles.toTypedArray(),
        timed(zone, "20240105T090000", "20240105T100000", "RRULE:FREQ=WEEKLY;BYDAY=MO,WE,FR;UNTIL=20270401T120000Z\n" +
            "EXDATE;TZID=$zone:20240110T090000,20261028T090000"),
        timed(zone, "20240105T121500", "20240105T130000", "RRULE:FREQ=DAILY;INTERVAL=3;COUNT=300"),
        timed(zone, "20240131T100000", "20240201T100000", "RRULE:FREQ=MONTHLY"),
        timed(zone, "20240229T100000", "20240229T110000", "RRULE:FREQ=YEARLY;UNTIL=20290301"),
        timed(zone, "20240103T170000", "20240103T180000", "RRULE:FREQ=WEEKLY;INTERVAL=2;UNTIL=20281231T170000"),
        timed(zone, "20240103T170000", "20240103T180000", "RRULE:FREQ=WEEKLY;UNTIL=20241399T000000Z"))
  }

  @Test fun theNewPathGivesTheSameEventsAsTheOldOneInEveryUnchangedZone() {
    // Unchanged: the JDK's rules and the shipped ones agree, so the JDK's Calendar is a fair reference.
    val unchanged = bundle.ids.filter { jdk.changedRules(it, own = "none") == null }
    assertTrue("${unchanged.size} of ${bundle.ids.size}", unchanged.size > 540)
    for (zone in unchanged) {
      assertNotNull(zone, everyZoneNew.changedRules(zone, own = "none"))
      val ics = everything(zone)
      for ((now, days) in listOf("2024-01-01T00:00:00Z" to 2600, "2026-10-01T00:00:00Z" to 60, "2029-02-10T00:00:00Z" to 45)) {
        assertEquals("$zone at $now", CalendarFeed.parse(ics, ms(now), days, null), CalendarFeed.parse(ics, ms(now), days, everyZoneNew))
      }
    }
  }

  @Test fun onAPortalUnchangedZonesDoNotEvenTakeTheNewPath() {
    val device = ZoneTimes(Device(bundle.ids) { bundle.rules(it) }, bundle)
    bundle.ids.forEach { assertNull(it, device.changedRules(it, own = "America/Los_Angeles")) }
  }

  @Test fun hoursThatHappenTwiceOrNotAtAllAreReadAsBefore() {
    val ics = feed(timed("America/New_York", "20261101T013000", "20261101T023000"),
        timed("America/New_York", "20260308T023000", "20260308T040000"),
        timed("Europe/London", "20261025T013000", "20261025T030000"), timed("Europe/London", "20260329T013000", "20260329T030000"))
    val now = ms("2026-01-01T00:00:00Z")
    val before = CalendarFeed.parse(ics, now, 365, null)
    assertEquals(4, before.size)
    assertEquals(before, CalendarFeed.parse(ics, now, 365, everyZoneNew))
  }

  @Test fun thePortalsOwnZoneStaysWithItsClockUnderAnyName() {
    TimeZone.setDefault(TimeZone.getTimeZone("America/Vancouver"))
    val zones = old("America/Vancouver" to -8, "Canada/Pacific" to -8, "Africa/Cairo" to 2)
    listOf("America/Vancouver", "Canada/Pacific").forEach { assertNull(it, zones.changedRules(it, own = "America/Vancouver")) }
    assertNotNull(zones.changedRules("Africa/Cairo", own = "America/Vancouver"))
    // From anywhere else it is a named zone like any other.
    assertNotNull(zones.changedRules("America/Vancouver", own = "Africa/Cairo"))
    val ics = everything("America/Vancouver")
    val now = ms("2026-10-01T00:00:00Z")
    assertEquals(CalendarFeed.parse(ics, now, 200, null), CalendarFeed.parse(ics, now, 200, zones))
  }

  @Test fun allDayAndFloatingEventsNeverMove() {
    val zones = old("Asia/Amman" to 2, "Africa/Cairo" to 2, "Asia/Almaty" to 6)
    val ics = feed("DTSTART;VALUE=DATE:20261030\nDTEND;VALUE=DATE:20261101",
        "DTSTART;TZID=Asia/Amman;VALUE=DATE:20261030", "DTSTART;VALUE=DATE:20260424\nRRULE:FREQ=WEEKLY",
        "DTSTART:20261030T090000\nDTEND:20261030T100000", "DTSTART:20261005T090000\nRRULE:FREQ=DAILY;COUNT=60")
    listOf("America/Los_Angeles", "Asia/Amman", "Africa/Cairo", "Asia/Almaty").forEach { portal ->
      TimeZone.setDefault(TimeZone.getTimeZone(portal))
      val now = ms("2026-10-01T00:00:00Z")
      val before = CalendarFeed.parse(ics, now, 60, null)
      assertTrue(before.any { it.allDay })
      assertEquals(portal, before, CalendarFeed.parse(ics, now, 60, zones))
    }
  }

  @Test fun outlookNamesCustomZonesAndUnknownOnesAreReadAsBefore() {
    val zones = old("Asia/Amman" to 2)
    val block = "BEGIN:VTIMEZONE\nTZID:Office\nBEGIN:STANDARD\nDTSTART:16010101T000000\nTZOFFSETFROM:+0300\nTZOFFSETTO:+0300\n" +
        "END:STANDARD\nEND:VTIMEZONE\n"
    listOf("Pacific Standard Time", "Jordan Standard Time", "(UTC+02:00) Amman", "Office", "Mars/Base", "",
        "/example.org/Europe/Berlin").forEach { name ->
      val ics = feed(timed(name, "20261005T090000", "20261005T100000", "RRULE:FREQ=WEEKLY;COUNT=5"))
          .replace("BEGIN:VCALENDAR\n", "BEGIN:VCALENDAR\n$block")
      val before = starts(ics, "2026-10-01T00:00:00Z", null)
      // Read as GMT; a name with a colon in it has always lost its event (the line is split at the first colon).
      assertEquals(name, "2026-10-05T09:00:00Z".takeIf { ':' !in name }, before.firstOrNull())
      assertEquals(name, before, starts(ics, "2026-10-01T00:00:00Z", zones))
    }
  }

  // --- zones whose clocks changed ---

  @Test fun anEventInAZoneThatChangedIsAtItsCurrentHour() {
    val zones = old("America/Mexico_City" to -5, "Asia/Almaty" to 6)
    val ics = feed(timed("America/Mexico_City", "20260715T090000", "20260715T100000"), timed("Asia/Almaty", "20260716T090000", "20260716T100000"))
    val events = CalendarFeed.parse(ics, ms("2026-07-01T00:00:00Z"), 45, zones)
    assertEquals(listOf(ms("2026-07-15T15:00:00Z"), ms("2026-07-16T04:00:00Z")), events.map { it.startMillis })
    assertTrue(events.all { it.endMillis - it.startMillis == 3_600_000L })
  }

  @Test fun aZoneTheDeviceHasNeverHeardOfIsNoLongerGmt() {
    val ics = feed(timed("Europe/Kyiv", "20260715T090000", "20260715T100000"))
    assertEquals(listOf("2026-07-15T06:00:00Z"), starts(ics, "2026-07-01T00:00:00Z", old()))
  }

  @Test fun aWeeklyMeetingKeepsItsLocalHourAcrossTheChange() {
    // Cairo's summer time came back after 2020d; in 2026 it starts on Friday 24 April.
    val ics = feed(timed("Africa/Cairo", "20260105T100000", "20260105T110000", "RRULE:FREQ=WEEKLY;BYDAY=MO"))
    assertEquals(listOf("2026-04-13T08:00:00Z", "2026-04-20T08:00:00Z", "2026-04-27T07:00:00Z", "2026-05-04T07:00:00Z"),
        starts(ics, "2026-04-10T00:00:00Z", old("Africa/Cairo" to 2), days = 26))
    // Jordan stayed on summer time from October 2022: the hour in UTC no longer moves that winter.
    val amman = feed(timed("Asia/Amman", "20221018T100000", "20221018T110000", "RRULE:FREQ=WEEKLY;COUNT=4"))
    assertEquals(listOf("2022-10-18T07:00:00Z", "2022-10-25T07:00:00Z", "2022-11-01T07:00:00Z", "2022-11-08T07:00:00Z"),
        starts(amman, "2022-10-15T00:00:00Z", old("Asia/Amman" to 2)))
  }

  @Test fun endsAndExceptionsFollowTheSameRules() {
    val zones = old("Africa/Cairo" to 2)
    fun cairo(rule: String) = starts(feed(timed("Africa/Cairo", "20260427T100000", "20260427T110000", rule)), "2026-04-20T00:00:00Z", zones)
    val days = (27..30).map { "2026-04-${it}T07:00:00Z" }
    assertEquals(days, cairo("RRULE:FREQ=DAILY;COUNT=4"))
    // 07:00 UTC is exactly the last one's start; a second earlier leaves it out.
    assertEquals(days, cairo("RRULE:FREQ=DAILY;UNTIL=20260430T070000Z"))
    assertEquals(days.dropLast(1), cairo("RRULE:FREQ=DAILY;UNTIL=20260430T065959Z"))
    assertEquals(days, cairo("RRULE:FREQ=DAILY;UNTIL=20260430"))
    assertEquals(days - days[1], cairo("RRULE:FREQ=DAILY;COUNT=4\nEXDATE;TZID=Africa/Cairo:20260428T100000"))
    assertEquals(days - days[2], cairo("RRULE:FREQ=DAILY;COUNT=4\nEXDATE:20260429T070000Z"))
  }

  @Test fun aNewerDeviceKeepsItsOwnRules() {
    val device = object : DeviceZones {
      override val version = "2099a"
      override val ids = setOf("Asia/Amman")
      override fun rules(id: String): ZoneRules = ZoneOffset.ofHours(9).rules
    }
    assertNull(ZoneTimes(device, bundle).changedRules("Asia/Amman", own = "none"))
  }
}
