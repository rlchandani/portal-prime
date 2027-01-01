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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** One damaged event costs the household that event, not its calendar. What isn't a calendar is still refused. */
class CalendarStrayLineTest {
  private val now = Instant.parse("2026-11-17T07:00:00Z").toEpochMilli()
  private val url = "https://fixture.invalid/calendar.ics"
  private val zoneBefore = TimeZone.getDefault()

  @Before fun utc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  @After fun restore() = TimeZone.setDefault(zoneBefore)

  private val zone = arrayOf("BEGIN:VTIMEZONE", "TZID:Made up", "BEGIN:STANDARD", "DTSTART:19700101T000000", "TZOFFSETFROM:+0300",
      "TZOFFSETTO:+0300", "END:STANDARD", "END:VTIMEZONE")
  private val choir = arrayOf("BEGIN:VEVENT", "UID:choir@example.test", "SUMMARY:Choir", "DTSTART:20261118T190000Z",
      "DTEND:20261118T200000Z", "END:VEVENT")
  private val dentist = arrayOf("BEGIN:VEVENT", "UID:dentist@example.test", "SUMMARY:Dentist", "DTSTART;TZID=Made up:20261119T120000",
      "DTEND;TZID=Made up:20261119T130000", "END:VEVENT")

  private fun calendar(vararg lines: String) = (listOf("BEGIN:VCALENDAR", "VERSION:2.0") + lines + "END:VCALENDAR").joinToString("\r\n")
  private val good = calendar(*zone, *choir, *dentist)

  /** An event with [lines] in the middle of its description, before its name and place. */
  private fun gift(vararg lines: String, end: String? = "END:VEVENT") = (listOf("BEGIN:VEVENT", "UID:gift@example.test",
      "DTSTART:20261117T190000Z", "DTEND:20261117T200000Z", "DESCRIPTION:The evening") + lines +
      listOf("LOCATION:12 Example Street", "SUMMARY:Private: gift") + listOfNotNull(end)).toTypedArray()

  private fun read(feed: String?) = CalendarFeedReader({ feed }).read(url, now, 45)

  private fun shown(result: CalendarFeed.Result): List<String> {
    assertFalse("the calendar could be read", result.unavailable)
    // Not even the event itself has a place any more, for a person's own Home doesn't hide one.
    result.events.filter { it.title == "Private" }.forEach { assertNull(it.location) }
    return result.events.map(WhosThereContent::forShared).onEach { if (it.title == "Private") assertNull(it.location) }.map { it.title }
  }

  @Test fun aStrayLineHarmsOnlyItsOwnEvent() {
    for (stray in listOf("Begin: 7 PM", "End: 9 PM", "Begin:", "End:", "Begin:Lunch", "End:Lunch", "BEGIN:VALARM", "End:VALARM", "END:VEVENT")) {
      assertEquals(stray, listOf("Private", "Choir", "Dentist"), shown(read(calendar(*zone, *gift(stray), *choir, *dentist))))
      assertEquals("$stray, in the last event", listOf("Private", "Choir", "Dentist"),
          shown(read(calendar(*zone, *choir, *dentist, *gift(stray)))))
    }
  }

  /** The household's words for what is at [where], and the place of everything that isn't private. */
  private fun named(feed: String) = read(feed).also { assertFalse(it.unavailable) }.events.map { it.title to it.location }

  private val place = "LOCATION:12 Example Street"
  private val times = arrayOf("DTSTART:20261117T190000Z", "DTEND:20261117T200000Z")

  @Test fun aStrayEndDoesNotPartAPrivateEventFromItsPlace() {
    for (after in listOf(arrayOf("SUMMARY:Private: gift"), arrayOf("X-APPLE-TRAVEL:x", "SUMMARY:Private: gift"), arrayOf("X-APPLE-TRAVEL:x"), arrayOf("more of it", "", "SUMMARY:Private: gift"),
        arrayOf("BEGIN:VALARM", "ACTION:EMAIL", "SUMMARY:Alarm notification", "END:VALARM", "SUMMARY:Private: gift"))) {
      val gift = arrayOf("BEGIN:VEVENT", *times, place, "DESCRIPTION:The evening", "END:VEVENT", *after, "END:VEVENT")
      val why = after.joinToString()
      assertEquals(why, listOf("Private" to null, "Choir" to null, "Dentist" to null), named(calendar(*zone, *gift, *choir, *dentist)))
      assertEquals("$why, at the end", listOf("Private" to null, "Choir" to null, "Dentist" to null),
          named(calendar(*zone, *choir, *dentist, *gift)))
    }
  }

  @Test fun aStrayBeginDoesNotPartAPrivateEventFromItsPlace() {
    for (between in listOf(emptyArray(), arrayOf("SUMMARY:Lunch"), arrayOf("UID:pasted@example.test", "SUMMARY:Lunch"))) {
      val gift = arrayOf("BEGIN:VEVENT", "SUMMARY:Private: gift", "DESCRIPTION:The evening", "BEGIN:VEVENT", *between, *times, place, "END:VEVENT")
      assertEquals(between.joinToString(), listOf("Private" to null, "Choir" to null, "Dentist" to null),
          named(calendar(*zone, *gift, *choir, *dentist)))
    }
    val both = arrayOf("BEGIN:VEVENT", *times, "SUMMARY:Private: gift", "END:VEVENT", "and then", "BEGIN:VEVENT", "SUMMARY:Lunch",
        "DTSTART:20261117T210000Z", place, "END:VEVENT")
    assertEquals("an END and a BEGIN", listOf("Private" to null, "Private" to null, "Choir" to null, "Dentist" to null),
        named(calendar(*zone, *both, *choir, *dentist)))
  }

  @Test fun looseLinesBetweenTwoEventsMakeBothPrivate() {
    for (stray in listOf("Begin: 7 PM", "End:Lunch", "Begin:Lunch", "LOCATION:12 Example Street", "BEGIN:VTODO"))
      assertEquals(stray, listOf("Private", "Private"), shown(read(calendar(*zone, *choir, stray, *dentist))))
    assertEquals("after an END the next one is clear", listOf("Private", "Dentist"), shown(read(calendar(*zone, *choir, "END:VEVENT", *dentist))))
    assertEquals("before the first event", listOf("Choir", "Dentist"), shown(read(calendar(*zone, "Begin: 7 PM", *choir, *dentist))))
    assertEquals("after the last", listOf("Choir", "Private"), shown(read(calendar(*zone, *choir, *dentist, "NOTE:x"))))
  }

  @Test fun otherPartsAndEmptyLinesBetweenEventsHarmNone() {
    val todo = arrayOf("BEGIN:VTODO", "SUMMARY:Buy milk", "BEGIN:VALARM", "END:VALARM", "END:VTODO")
    for (between in listOf(todo, zone, arrayOf("", " "), arrayOf("X-WR-CALNAME:Home", "x-other;A=b:c"), arrayOf("BEGIN:X-OTHER", "A:b", "END:X-OTHER"), arrayOf(*todo, *zone)))
      assertEquals(between.joinToString(), listOf("Choir", "Dentist"), shown(read(calendar(*zone, *choir, *between, *dentist, *between))))
  }

  @Test fun anEventWithoutItsEndHarmsAtMostTheNext() {
    val open = gift(end = null)
    assertEquals(listOf("Private", "Private", "Dentist"), shown(read(calendar(*zone, *open, *choir, *dentist))))
    assertEquals(listOf("Private", "Choir", "Dentist"), shown(read(calendar(*zone, *choir, *dentist, *open))))
    val first = read(calendar(*zone, *choir.dropLast(1).toTypedArray(), *dentist)).events.first()
    assertEquals("its own time", Instant.parse("2026-11-18T20:00:00Z").toEpochMilli(), first.endMillis)
  }

  @Test fun aPastedInvitationStaysInItsOwnEvent() {
    val pasted = arrayOf("BEGIN:VEVENT", "SUMMARY:Pasted", "DTSTART:20261117T210000Z", "END:VEVENT")
    val result = shown(read(calendar(*zone, *gift(*pasted), *choir, *dentist)))
    assertEquals("the pasted one may hold a line of the other", listOf("Private", "Private", "Choir", "Dentist"), result)
  }

  @Test fun aWholeCalendarPastedIntoAnEventCostsNothing() {
    val pasted = calendar(*zone, "BEGIN:VEVENT", "SUMMARY:Pasted", "LOCATION:Elsewhere", "DTSTART:20261117T210000Z", "END:VEVENT").split("\r\n").toTypedArray()
    assertEquals(listOf("Private", "Choir", "Dentist"), shown(read(calendar(*zone, *gift(*pasted), *choir, *dentist))))
    val lunch = arrayOf("BEGIN:VEVENT", *times, place, "DESCRIPTION:See below", *pasted, "SUMMARY:Lunch", "END:VEVENT")
    assertEquals(listOf("Lunch" to "12 Example Street", "Choir" to null, "Dentist" to null), named(calendar(*zone, *lunch, *choir, *dentist)))
    val cut = calendar(*zone, *lunch, *choir, *dentist)
    for (length in cut.indices) assertRefused("after $length", cut.take(length))
    assertRefused("one that never ends", calendar(*zone, *gift("BEGIN:VCALENDAR"), *choir))
    assertRefused("a broken calendar, then a real one",
        calendar(*zone, *choir.dropLast(1).toTypedArray()).removeSuffix("END:VCALENDAR") + good)
    assertRefused("a calendar with a broken event, then a real one", calendar(*zone, *choir, *choir.dropLast(1).toTypedArray()) + "\r\n" + good)
  }

  @Test fun aMovedInstanceBesideADamagedEventStaysMoved() {
    val weekly = choir.map { if (it.startsWith("SUMMARY")) "RRULE:FREQ=WEEKLY;COUNT=1\r\nSUMMARY:Choir" else it }.toTypedArray()
    val moved = arrayOf("BEGIN:VEVENT", "UID:choir@example.test", "RECURRENCE-ID:20261118T190000Z", "SUMMARY:Choir, later",
        "DTSTART:20261118T210000Z", "DTEND:20261118T220000Z", "END:VEVENT")
    assertEquals(listOf("Private", "Choir, later", "Private"), shown(read(calendar(*zone, *weekly, *gift(end = null), *dentist, *moved))))
  }

  /** A reader that has read [good] once and then gets [feed]. */
  private fun afterGood(feed: String?): CalendarFeed.Result {
    var response: String? = good
    val reader = CalendarFeedReader({ response })
    assertEquals(listOf("Choir", "Dentist"), shown(reader.read(url, now, 45)))
    response = feed
    return reader.read(url, now, 45, forceRefresh = true)
  }

  private fun assertRefused(why: String, feed: String?) {
    val kept = afterGood(feed)
    assertTrue("$why: said so", kept.unavailable)
    assertEquals("$why: the last good copy stays", listOf("Choir", "Dentist"), kept.events.map { it.title })
    val first = read(feed)
    assertTrue("$why: said so without a copy", first.unavailable)
    assertTrue("$why: nothing of it is shown", first.events.isEmpty())
  }

  @Test fun aFeedThatBreaksOffAnywhereIsRefused() {
    for (length in good.indices) assertRefused("after $length of ${good.length}", good.take(length))
    val stray = calendar(*gift("Begin:Lunch"), *choir)
    for (length in stray.indices) assertRefused("with a stray line, after $length", stray.take(length))
  }

  @Test fun whatIsNoCalendarIsRefused() {
    val login = "<!DOCTYPE html>\n<html><head><title>Sign in</title></head>\n<body>Begin: your session</body></html>"
    for ((why, feed) in listOf("a login page" to login, "a page with a calendar in it" to "<pre>\n$good\n</pre>", "nothing" to "",
        "blank" to "\r\n \r\n", "no answer" to null, "words" to "Begin:VCALENDARS\nEND:VCALENDAR", "more after the end" to "$good\r\n<p>",
        "two in one" to "$good\r\n$good", "one inside another" to calendar(*choir, "BEGIN:VCALENDAR", "END:VCALENDAR")))
      assertRefused(why, feed)
  }

  @Test fun damageThatReachesFurtherThanOneEventIsRefused() {
    assertRefused("a zone that never ends", calendar(*zone.dropLast(1).toTypedArray(), *choir, *dentist))
    assertRefused("no event is whole", calendar(*choir.dropLast(1).toTypedArray()))
    assertRefused("none of two is whole", calendar(*choir.dropLast(1).toTypedArray(), *gift(end = null)))
    assertTrue("but an empty calendar is one", shown(afterGood(calendar())).isEmpty())
  }

  @Test fun anUnreadableDateOrRuleStaysWithItsEvent() {
    val dates = listOf("", "x", "20261399", "20260230T100000Z", "20261117T250000Z", "00000000T000000Z", "00000101", "99991231T235959Z",
        "-20261117", "20261117T10", "\u0662\u0660\u0662\u0666\u0661\u0661\u0661\u0667", "99999999999999999999")
    val rules = listOf("", "FREQ", "FREQ=", ";;==;", "FREQ=SECONDLY", "FREQ=DAILY;INTERVAL=0", "FREQ=DAILY;INTERVAL=-1", "FREQ=DAILY;COUNT=-1",
        "FREQ=DAILY;UNTIL=x", "FREQ=DAILY;UNTIL=99999999T999999Z", "FREQ=DAILY;UNTIL=00000101T000000Z", "FREQ=WEEKLY;BYDAY=XX",
        "FREQ=WEEKLY;BYDAY=MO;WKST=", "FREQ=WEEKLY;BYDAY=MO;INTERVAL=2147483647", "FREQ=DAILY;INTERVAL=2147483647",
        "FREQ=MONTHLY;INTERVAL=2147483647", "FREQ=MONTHLY;BYDAY=2TU;INTERVAL=2147483647", "FREQ=MONTHLY;BYMONTHDAY=99",
        "FREQ=MONTHLY;BYSETPOS=0", "FREQ=YEARLY;INTERVAL=2147483647", "FREQ=YEARLY;BYMONTH=13", "FREQ=YEARLY;BYMONTHDAY=31;INTERVAL=2147483647",
        "FREQ=YEARLY;COUNT=2147483647", "FREQ=DAILY;INTERVAL=99999999999999999999")
    for (tzid in listOf("", ";TZID=Made up", ";TZID=No/Such")) {
      val start = "DTSTART$tzid:20261110T100000"
      val broken = dates.flatMap { listOf(listOf("DTSTART$tzid:$it"), listOf(start, "DTEND$tzid:$it"), listOf(start, "DURATION:$it"),
          listOf(start, "RRULE:FREQ=DAILY", "EXDATE$tzid:$it"), listOf(start, "RECURRENCE-ID$tzid:$it"),
          listOf("DTSTART$tzid:$it", "RRULE:FREQ=DAILY")) } + rules.map { listOf(start, "RRULE:$it") } +
          rules.map { listOf("DTSTART;VALUE=DATE:20261110", "RRULE:$it") }
      for (lines in broken) {
        val event = (listOf("BEGIN:VEVENT", "UID:broken@example.test", "SUMMARY:Broken") + lines + "END:VEVENT").toTypedArray()
        val others = shown(read(calendar(*zone, *event, *choir, *event, *dentist))).filter { it != "Broken" }
        assertEquals("$lines", listOf("Choir", "Dentist"), others)
      }
      val all = broken.flatMap { listOf("BEGIN:VEVENT", "SUMMARY:Broken") + it + "END:VEVENT" }.toTypedArray()
      assertEquals("all at once", listOf("Choir", "Dentist"), shown(read(calendar(*zone, *all, *choir, *dentist))).filter { it != "Broken" })
    }
  }

  @Test fun anUnreadableInstanceLeavesItsSeriesAlone() {
    val series = arrayOf("BEGIN:VEVENT", "UID:choir@example.test", "SUMMARY:Choir", "DTSTART:20261118T190000Z", "DTEND:20261118T200000Z",
        "RRULE:FREQ=DAILY;COUNT=2", "END:VEVENT")
    for (instance in listOf("", "x", "20261399T190000Z")) {
      val broken = arrayOf("BEGIN:VEVENT", "UID:choir@example.test", "RECURRENCE-ID:$instance", "SUMMARY:Broken", "DTSTART:x", "END:VEVENT")
      assertEquals(instance, listOf("Choir", "Choir"), shown(read(calendar(*series, *broken))))
    }
  }
}
