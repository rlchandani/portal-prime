/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Every date and time is read as [CalendarReadBefore] read it: a wrong time is worse than a slow one. */
class CalendarReadSameTimesTest {
  private val home = TimeZone.getDefault()
  private val stamp = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)
  private val utc = TimeZone.getTimeZone("UTC")
  private val newYork = TimeZone.getTimeZone("America/New_York")
  private val noParameters = emptyMap<String, String>()

  @Before fun portalInNewYork() = TimeZone.setDefault(newYork)
  @After fun restore() = TimeZone.setDefault(home)

  private fun zones(lines: List<String> = emptyList(), portal: TimeZone = newYork) =
      CalendarZones(lines, portal, CalendarSamples.portal, CalendarWork())

  /** Compares one value and returns whether it is a date at all. */
  private fun same(value: String, params: Map<String, String> = noParameters, portal: TimeZone = newYork,
      zones: CalendarZones? = null, locale: Locale = Locale.US): Boolean {
    val property = CalendarProperty("DTSTART", params, value)
    val before = CalendarReadBefore.parseDt(property, portal, locale, zones)
    val now = CalendarFeed.parseDt(property, portal, locale, zones)
    if (before != now) fail("\"$value\" $params on a Portal in ${portal.id}, $locale: was $before, is $now")
    return now != null
  }

  private fun sameUntil(value: String, zone: TimeZone) {
    val before = CalendarReadBefore.parseUntil(value, zone)
    val now = CalendarFeed.parseUntil(value, zone)
    if (before != now) fail("UNTIL \"$value\" in ${zone.id}: was $before, is $now")
  }

  // --- clock changes ---

  /** Each quarter of an hour from a day before to a day after both of this year's clock changes in [id]. */
  private fun aroundClockChanges(id: String): List<LocalDateTime> {
    val rules = ZoneId.of(id).rules
    val first = rules.nextTransition(Instant.parse("2026-01-01T00:00:00Z"))
    val second = rules.nextTransition(first.instant)
    val times = listOf(first, second).flatMap { change ->
      val from = change.dateTimeBefore.toLocalDate().atStartOfDay().minusDays(1)
      (0L until 4L * 24 * 3).map { from.plusMinutes(15 * it) }
    }
    assertTrue("$id has a skipped time", times.any { rules.getValidOffsets(it).isEmpty() })
    assertTrue("$id has a time that comes twice", times.any { rules.getValidOffsets(it).size == 2 })
    return times
  }

  @Test fun everyQuarterOfAnHourAroundTheClockChanges() {
    // An hour in the north, an hour at another time of night, and half an hour in the south.
    for (id in listOf("America/New_York", "Europe/Berlin", "Australia/Lord_Howe")) {
      val zone = TimeZone.getTimeZone(id)
      for (time in aroundClockChanges(id)) {
        val minute = time.format(stamp).dropLast(2)
        for (second in listOf("00", "59", "60")) {
          val value = minute + second
          assertTrue(value, same(value, mapOf("TZID" to id), zones = zones()))
          assertTrue(value, same(value, portal = zone, zones = zones(portal = zone)))
          assertTrue(value, same(value + "Z", portal = zone))
          sameUntil(value, zone)
          sameUntil(value + "Z", zone)
        }
      }
    }
  }

  @Test fun everyQuarterOfAnHourInAZoneTheFeedDescribes() {
    val name = "Customized Time Zone"
    val zones = zones(CalendarFeed.unfold(CalendarSamples.feed("exchange")))
    val rules = zones.of(name).rules
    assertNotNull("the feed's own rules are used", rules)
    val change = rules!!.nextTransition(Instant.parse("2026-01-01T00:00:00Z"))
    for (each in listOf(change, rules.nextTransition(change.instant))) {
      val from = each.dateTimeBefore.toLocalDate().atStartOfDay().minusDays(1)
      for (quarter in 0L until 4L * 24 * 3) {
        val minute = from.plusMinutes(15 * quarter).format(stamp).dropLast(2)
        for (second in listOf("00", "60")) assertTrue(same(minute + second, mapOf("TZID" to name), zones = zones))
      }
    }
  }

  @Test fun daysWithoutAMidnightAndDaysThatNeverWere() {
    for ((id, day) in listOf("America/Sao_Paulo" to "20181104", "Asia/Beirut" to "20260329", "Pacific/Apia" to "20111230")) {
      val zone = TimeZone.getTimeZone(id)
      assertTrue(same(day, portal = zone))
      sameUntil(day, zone)
      for (hour in 0..23) assertTrue(same("%sT%02d3000".format(Locale.US, day, hour), portal = zone))
    }
  }

  // --- what is a date ---

  @Test fun everyDayOfTheMonthThatExistsOrNot() {
    // 1582 is where java.util changes from the Julian to the Gregorian calendar; 1900 and 2100 have no 29 February.
    val years = listOf(0, 1, 100, 1500, 1581, 1582, 1583, 1600, 1601, 1883, 1900, 1969, 1970, 2000, 2024, 2025, 2026, 2100, 9999)
    var dates = 0
    for (year in years) for (month in 0..13) for (day in 0..32) {
      val value = "%04d%02d%02d".format(Locale.US, year, month, day)
      val exists = same(value, mapOf("VALUE" to "DATE"))
      if (exists && year == 2026) dates++
      assertEquals(value, exists, same(value + "T090000Z"))
      assertEquals(value, exists, same(value + "T090000"))
      for (zone in listOf(utc, newYork)) {
        sameUntil(value, zone)
        sameUntil(value + "T235959", zone)
      }
    }
    assertEquals(365, dates)
  }

  @Test fun everyTimeOfDayThatExistsOrNot() {
    val pairs = listOf(0, 1, 9, 10, 29, 30, 58, 59, 60, 61, 99)
    var times = 0
    for (hour in (0..25) + 99) for (minute in pairs) for (second in pairs) {
      val value = "20260613T%02d%02d%02d".format(Locale.US, hour, minute, second)
      if (same(value)) times++
      same(value + "Z")
      same(value, mapOf("TZID" to "Asia/Kolkata"), zones = zones())
      sameUntil(value, newYork)
      sameUntil(value + "Z", newYork)
    }
    assertEquals("24 hours, minutes to 59, seconds to 60", 24 * 8 * 9, times)
  }

  @Test fun textThatIsNoDateOrOnlyNearlyOne() {
    val values = listOf("", " ", "Z", "T", "bad", "2026", "2026061", "202606133", "20260613junk", "2026-06-13", "2026T613", "+2026061",
        "-2026061", " 20260613 ", "20260613Z", "20260613T", "20260613T0900", "20260613T09000", "20260613T0900000", "20260613t090000",
        "20260613 090000", "20260613T090000z", "20260613T090000ZZ", "20260613T090000Zjunk", "20260613T090000junkZ", "20260613T-90000",
        "20260613T+90000", "20260613T 90000", "20260613T09 000", " 20260613T090000Z ", "20260613T090000 Z", "20260613T090000,20260614T090000",
        "20260613T090000Z,bad", "bad,20260613T090000Z", "20260613,20260614", ",20260613", "20260613T090000+0200", "20260613T09:00:00",
        "\u0662\u0660\u0662\u0666\u0660\u0666\u0661\u0663", "20260613T\u0660\u06690000", "20260613T\u0660\u0669\u0660\u0660\u0660\u0660Z")
    val parameters = listOf(noParameters, mapOf("VALUE" to "DATE"), mapOf("VALUE" to "date"), mapOf("VALUE" to "DATE-TIME"),
        mapOf("TZID" to "Europe/Berlin"), mapOf("TZID" to "Nowhere"), mapOf("TZID" to ""), mapOf("TZID" to "UTC+05:30"),
        mapOf("TZID" to "W. Europe Standard Time"), mapOf("TZID" to "Europe/Berlin", "VALUE" to "DATE"))
    for (value in values) {
      for (params in parameters) {
        same(value, params, zones = zones())
        same(value, params, zones = null)
      }
      for (zone in listOf(utc, newYork)) sameUntil(value, zone)
    }
  }

  @Test fun aPortalSetToAnotherCalendarOrOtherDigits() {
    val locales = listOf(Locale.forLanguageTag("th-TH-u-ca-buddhist"), Locale("ja", "JP", "JP"), Locale.forLanguageTag("ar-EG"), Locale.GERMANY)
    for (locale in locales) for (value in listOf("20260613", "20260229", "20260613T090000", "20260613T090000Z")) same(value, locale = locale)
  }

  @Test fun anyTimeInAnyZone() {
    val random = Random(185)
    val ids = TimeZone.getAvailableIDs()
    val first = LocalDateTime.of(1850, 1, 1, 0, 0)
    repeat(40_000) {
      val id = ids[random.nextInt(ids.size)]
      val value = first.plusDays(random.nextInt(365 * 250).toLong()).plusSeconds(random.nextInt(86_400).toLong()).format(stamp)
      val zone = TimeZone.getTimeZone(id)
      assertTrue(value, same(value, portal = zone))
      assertTrue(value, same(value.take(8), portal = zone))
    }
  }

  // --- whole feeds ---

  @Test fun wholeFeedsGiveTheSameEvents() {
    val feeds = listOf("google", "google-moved", "icloud", "outlook-com", "exchange").associateWith(CalendarSamples::feed) +
        mapOf("work" to CalendarLoad.workCalendar(true), "made up" to CalendarReadCostTest.feed(500))
    for (id in listOf("America/New_York", "Europe/Berlin", "Australia/Lord_Howe")) {
      TimeZone.setDefault(TimeZone.getTimeZone(id))
      for ((name, ics) in feeds) for (at in listOf("2026-03-01T00:00:00Z", "2026-10-01T00:00:00Z")) {
        val now = Instant.parse(at).toEpochMilli()
        val before = CalendarReadBefore.parse(ics, now, 60, CalendarSamples.portal)
        assertEquals("$name in $id at $at", before, CalendarFeed.parse(ics, now, 60, CalendarSamples.portal))
      }
    }
  }
}
