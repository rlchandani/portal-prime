/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What stands inside an event (alarms and any other part) never becomes the event's own. */
class CalendarNestedPartsTest {
  private val now = Instant.parse("2026-11-17T07:00:00Z").toEpochMilli()

  private fun feed(title: String, vararg nested: String, after: List<String> = emptyList()) = (listOf("BEGIN:VCALENDAR",
      "PRODID:-//Google Inc//Google Calendar 70.9054//EN", "VERSION:2.0", "CALSCALE:GREGORIAN", "METHOD:PUBLISH",
      "BEGIN:VEVENT", "DTSTART:20261117T090000Z", "DTEND:20261117T100000Z", "DTSTAMP:20261101T080000Z",
      "UID:made-up-event@example.test", "CREATED:20261101T080000Z", "LAST-MODIFIED:20261101T080000Z",
      "LOCATION:12 Example Street", "SEQUENCE:0", "STATUS:CONFIRMED", "SUMMARY:$title", "TRANSP:OPAQUE") + nested + after +
      listOf("END:VEVENT", "END:VCALENDAR")).joinToString("\r\n")

  /** As Google writes a notification of the kind "Email". */
  private val email = arrayOf("BEGIN:VALARM", "ACTION:EMAIL", "ATTENDEE:mailto:somebody@example.test",
      "SUMMARY:Alarm notification", "DESCRIPTION:This is an event reminder", "TRIGGER:-P0DT0H30M0S", "END:VALARM")

  private fun only(ics: String) = CalendarFeed.parse(ics, now).single()

  @Test fun anEmailReminderLeavesTheEventItsName() {
    assertEquals("Dentist", only(feed("Dentist", *email)).title)
    assertEquals("Maya: Dentist", only(feed("Maya: Dentist", *email, *email)).title)
  }

  @Test fun aPrivateEventWithAnEmailReminderStaysPrivate() {
    val event = only(feed("Private: gift", *email))
    assertTrue(WhosThereContent.isPrivate(event.title))
    val shown = WhosThereContent.forShared(event)
    assertEquals("Private", shown.title)
    assertNull("the place", shown.location)
  }

  @Test fun noPartInsideAnEventReachesAnyOfItsFields() {
    val nested = arrayOf("begin:x-vendor-part", "SUMMARY:Outer", "BEGIN:VALARM", "SUMMARY:Inner", "END:VALARM",
        "SUMMARY:Outer again", "LOCATION:Somewhere else", "DTSTART:20261118T090000Z", "DTEND:20261119T090000Z",
        "STATUS:CANCELLED", "RRULE:FREQ=DAILY;COUNT=5", "EXDATE:20261117T090000Z", "end:x-vendor-part")
    val plain = only(feed("Dentist"))
    assertEquals(plain, only(feed("Dentist", *nested)))
    assertEquals("the event goes on after it", plain.copy(title = "Doctor"),
        only(feed("Dentist", *nested, after = listOf("SUMMARY:Doctor"))))
  }

  private val secret = arrayOf("LOCATION:12 Example Street", "SUMMARY:Private: gift")

  /** An event of these lines only, in the order given. */
  private fun event(vararg lines: String) = only((listOf("BEGIN:VCALENDAR", "BEGIN:VEVENT", "UID:made-up@example.test",
      "DTSTART:20261117T090000Z", "DTEND:20261117T100000Z") + lines + listOf("END:VEVENT", "END:VCALENDAR")).joinToString("\r\n"))

  private fun assertHidden(why: String, event: CalendarFeed.Event) {
    val shown = WhosThereContent.forShared(event)
    assertEquals(why, "Private", shown.title)
    assertNull("$why: the place", shown.location)
  }

  @Test fun aBadlyFoldedDescriptionOpensNothing() {
    for (line in listOf("Begin: 7 PM", "BEGIN:7 PM at the door", "begin:", "Begin:now!")) {
      val event = event("DESCRIPTION:The evening", line, *secret)
      assertEquals(line, "Private: gift", event.title)
      assertHidden(line, event)
    }
    assertEquals("Dentist", event("DESCRIPTION:Hours", "End: 8 PM", "SUMMARY:Dentist").title)
  }

  @Test fun anAlarmThatNeverEndsLeavesTheEventPrivate() {
    val alarm = arrayOf("BEGIN:VALARM", "ACTION:EMAIL", "SUMMARY:Alarm notification")
    assertHidden("its name comes after", event("LOCATION:12 Example Street", *alarm, "SUMMARY:Private: gift"))
    assertHidden("its name came before", event(*secret, *alarm))
    val open = event("LOCATION:12 Example Street", "SUMMARY:Maya: Dentist", *alarm)
    assertHidden("nobody knows what else it said", open)
    assertEquals("nor on anybody's own Home", "Private" to null, open.title to open.location)
    assertHidden("a word that looks like a part", event("DESCRIPTION:x", "Begin:Lunch", *secret, *email))
  }

  @Test fun onlyTheEndOfTheSameNameClosesAPart() {
    val inner = arrayOf("BEGIN:VALARM", "SUMMARY:Alarm notification", "END:X-PART", "SUMMARY:Still the alarm", "end:valarm ")
    val event = event("SUMMARY:Dentist", *inner)
    assertEquals("Dentist", event.title)
    assertEquals("what it held goes with it", "Dentist",
        event("SUMMARY:Dentist", "BEGIN:VALARM", "Begin:Lunch", "SUMMARY:Alarm notification", "END:VALARM").title)
  }

  @Test fun aBadlyFoldedLineDoesNotBringBackAMovedInstance() {
    val feed = listOf("BEGIN:VCALENDAR", "BEGIN:VEVENT", "UID:weekly@example.test", "SUMMARY:Choir", "DTSTART:20261117T090000Z",
        "DTEND:20261117T100000Z", "RRULE:FREQ=WEEKLY;COUNT=1", "END:VEVENT", "BEGIN:VEVENT", "DESCRIPTION:New time", "Begin: 7 PM",
        "UID:weekly@example.test", "RECURRENCE-ID:20261117T090000Z", "SUMMARY:Choir", "DTSTART:20261117T190000Z",
        "DTEND:20261117T200000Z", "END:VEVENT", "END:VCALENDAR").joinToString("\r\n")
    assertEquals(Instant.parse("2026-11-17T19:00:00Z").toEpochMilli(), only(feed).startMillis)
  }

  /** How often two names are compared, whatever a clock says. */
  private fun comparisons(body: List<String>): Int {
    var count = 0
    CalendarParts.own(body) { a, b -> count++; a.equals(b, ignoreCase = true) }
    return count
  }

  @Test fun partsThatNeverEndCostNoMoreThanTheirLines() {
    val n = 2_000
    val others = List(n) { "END:Y-$it" }
    for (open in listOf(CalendarParts.MAX_DEPTH, n)) {
      val body = List(open) { "BEGIN:X-$it" } + others
      val count = comparisons(body)
      assertTrue("$open open, ${body.size} lines: $count", count <= CalendarParts.MAX_DEPTH * body.size)
      assertTrue(CalendarParts.own(body).unsure)
    }
    val deepest = List(CalendarParts.MAX_DEPTH) { "BEGIN:X-$it" } + List(CalendarParts.MAX_DEPTH) { "END:X-${CalendarParts.MAX_DEPTH - 1 - it}" }
    val own = CalendarParts.own(listOf("SUMMARY:Dentist") + deepest + "LOCATION:Here")
    assertEquals(listOf("SUMMARY:Dentist", "LOCATION:Here") to false, own.lines to own.unsure)
  }
}
