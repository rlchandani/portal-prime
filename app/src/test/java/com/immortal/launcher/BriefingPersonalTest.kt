/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who's there? personal briefing: whose it is, what is theirs, and what stays private. */
class BriefingPersonalTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val hour = 3_600_000L
  /** Tuesday 17 November 2026, 07:05 UTC. */
  private val now = 1_794_899_100_000L
  private val midnight = now - 7 * hour - 5 * 60_000L

  private val maya = WhosTherePerson("p1", "Maya", WhosThereRole.ADULT, 0, 1L)
  private val dev = WhosTherePerson("p2", "Dev", WhosThereRole.KID, 2, 1L)

  private fun ui(view: WhosThereView, hidePrivate: Boolean = false) =
      WhosThereUi(view = view, people = listOf(maya, dev), hidePrivate = hidePrivate)

  private fun event(startHour: Double, title: String, private: Boolean = false, allDay: Boolean = false) = PersonalEvent(
      midnight + (startHour * hour).toLong(), midnight + (startHour * hour).toLong() + (if (allDay) 24 else 1) * hour, title, allDay, null,
      EventOwner.MINE, private)

  private fun personal(
      hide: Boolean = false,
      events: BriefingPart<List<PersonalEvent>?> = BriefingPart.Ready(listOf(event(8.5, "Stand-up"), event(12.5, "Lunch with Priya"))),
      reminders: List<String> = listOf("Clinic call", "Gift", "Passport"),
  ) = BriefingPersonalInputs("Maya", hide, events, reminders)

  private fun inputs(p: BriefingPersonalInputs?, speak: Boolean = true) = BriefingInputs(nowMs = now, zone = utc,
      locale = Locale.US, use24Hour = true, greeting = "Good morning", name = "The Rao family",
      weather = BriefingPart.Ready(BriefingWeather(14, 0, 16, 8, 10)),
      events = BriefingPart.Ready(listOf(CalendarFeed.Event(midnight + 9 * hour, midnight + 10 * hour, "Household thing", false))),
      listItems = listOf("Milk", "Maya: passport"), speakOn = speak, personal = p)

  private fun Briefing.section(kind: BriefingSectionKind) = sections.firstOrNull { it.kind == kind }

  @Test fun onlyARecognisedAdultsOwnHomeMakesItPersonal() {
    assertEquals(maya, BriefingPersonalPolicy.owner(ui(WhosThereView.Personal("p1", othersNear = false))))
    assertEquals(maya, BriefingPersonalPolicy.owner(ui(WhosThereView.Personal("p1", othersNear = true))))
    assertNull("a child's Home", BriefingPersonalPolicy.owner(ui(WhosThereView.Personal("p2", othersNear = false))))
    assertNull("unsure: is this you?", BriefingPersonalPolicy.owner(ui(WhosThereView.Personal("p1", false, confirm = true))))
    assertNull("two people: the family view", BriefingPersonalPolicy.owner(ui(WhosThereView.Family(listOf("p1", "p2")))))
    assertNull(BriefingPersonalPolicy.owner(ui(WhosThereView.Shared)))
    assertNull("someone else's Home is showing now", BriefingPersonalPolicy.owner(ui(WhosThereView.Personal("p1", false)), "p9"))
  }

  @Test fun privateItemsHideWhenWhosThereSaysSoOrOnceTheHoldEnds() {
    val alone = ui(WhosThereView.Personal("p1", false), hidePrivate = false)
    assertFalse(BriefingPersonalPolicy.hidePrivate(alone, holdOver = false))
    assertTrue("no one re-checks who's here while the briefing is open", BriefingPersonalPolicy.hidePrivate(alone, holdOver = true))
    assertTrue(BriefingPersonalPolicy.hidePrivate(ui(WhosThereView.Personal("p1", true), hidePrivate = true), holdOver = false))
  }

  @Test fun aloneTheBriefingIsTheirsCalendarAndReminders() {
    val b = BriefingBuilder.build(inputs(personal()))
    assertEquals("Good morning, Maya", b.title)
    assertTrue(b.subtitle.startsWith("Your briefing · 7:05 · "))
    assertEquals(listOf("8:30  Stand-up", "12:30  Lunch with Priya"), b.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertEquals(listOf("3 reminders", "Clinic call", "Gift", "Passport"), b.section(BriefingSectionKind.REMINDERS)!!.lines)
    assertNull("the household list isn't the personal briefing", b.section(BriefingSectionKind.LIST))
    assertEquals("Reminders are read aloud only when Maya is alone", b.note)
    assertTrue(b.complete)
    val spoken = b.spoken!!
    assertTrue(spoken, spoken.startsWith("Good morning, Maya."))
    assertTrue(spoken, "You have 3 reminders: Clinic call, Gift and Passport." in spoken)
    assertFalse(spoken, "Household thing" in spoken)
  }

  @Test fun withSomeoneElseNearNoPrivateItemShowsOrIsSpoken() {
    val events = BriefingPart.Ready(listOf(event(8.5, "Therapy", private = true), event(12.5, "Lunch with Priya")))
    val b = BriefingBuilder.build(inputs(personal(hide = true, events = events)))
    assertEquals(listOf("8:30  Private", "12:30  Lunch with Priya"), b.section(BriefingSectionKind.CALENDAR)!!.lines)
    val reminders = b.section(BriefingSectionKind.REMINDERS)!!
    assertTrue(reminders.muted)
    assertEquals(listOf("3 reminders, private", "Hidden while others may be near"), reminders.lines)
    val spoken = b.spoken!!
    listOf("Therapy", "Clinic", "Gift", "Passport", "reminder").forEach { assertFalse("$it in: $spoken", it in spoken) }
    assertTrue(spoken, "starting with something private at 8:30" in spoken)
  }

  @Test fun inKidsModeTheBriefingSaysSo() {
    val b = BriefingBuilder.build(inputs(personal(hide = true).copy(kidsMode = true)))
    assertEquals(listOf("3 reminders, private", "Hidden in Kids mode"), b.section(BriefingSectionKind.REMINDERS)!!.lines)
  }

  @Test fun loadingAndEmptyStatesAreTheirs() {
    val loading = BriefingBuilder.build(inputs(personal(events = BriefingPart.Loading)))
    assertEquals(listOf("Checking your calendar…"), loading.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertFalse("speech waits for their calendar", loading.complete)
    val none = BriefingBuilder.build(inputs(personal(events = BriefingPart.Ready(emptyList()), reminders = emptyList())))
    assertEquals(listOf("Nothing on your calendar today"), none.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertEquals(listOf("Nothing on your list"), none.section(BriefingSectionKind.REMINDERS)!!.lines)
    val noCalendar = BriefingBuilder.build(inputs(personal(events = BriefingPart.Ready(null))))
    assertTrue(noCalendar.section(BriefingSectionKind.CALENDAR)!!.muted)
  }

  @Test fun theirCalendarThatCannotBeReadIsNeverNothingToday() {
    fun day(events: List<PersonalEvent>, source: String?, unavailable: Boolean): Briefing =
        BriefingBuilder.build(inputs(personal().withDay(DayData(events, source, unavailable))))
    val url = "https://example.test/maya.ics"
    val good = day(emptyList(), url, unavailable = false)
    assertEquals(listOf("Nothing on your calendar today"), good.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertTrue(good.spoken!!, "Nothing on your calendar today." in good.spoken!!)
    val bad = day(emptyList(), url, unavailable = true)
    assertEquals(listOf("Couldn't read the calendar"), bad.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertTrue(bad.section(BriefingSectionKind.CALENDAR)!!.muted)
    assertTrue(bad.spoken!!, "I couldn't read the calendar." in bad.spoken!!)
    assertFalse(bad.spoken!!, "Nothing on" in bad.spoken!!)
    val kept = listOf(event(8.5, "Stand-up"))
    assertEquals(day(kept, url, unavailable = false), day(kept, url, unavailable = true))
    val none = day(emptyList(), source = null, unavailable = false)
    assertTrue(none.section(BriefingSectionKind.CALENDAR)!!.lines.single().startsWith("No calendar added"))
    assertFalse(none.spoken!!, "alendar" in none.spoken!!)
  }

  @Test fun pastEventsDropAndAllDayLeads() {
    val events = BriefingPart.Ready(listOf(event(6.0, "Gym"), event(9.0, "Review"), event(0.0, "Holiday", allDay = true)))
    val lines = BriefingBuilder.build(inputs(personal(events = events))).section(BriefingSectionKind.CALENDAR)!!.lines
    assertEquals(listOf("All day  Holiday", "9:00  Review"), lines)
  }

  @Test fun everyEventOfTheirDayIsCountedOnThePageAndAloud() {
    val firstThree = listOf("8:00  Event 1", "9:00  Event 2", "10:00  Event 3")
    for ((count, more) in listOf(3 to emptyList<String>(), 4 to listOf("and 1 more"), 9 to listOf("and 6 more"))) {
      val events = listOf(event(6.0, "Gym")) + (1..count).map { event(7.0 + it, "Event $it") }
      val b = BriefingBuilder.build(inputs(personal(events = BriefingPart.Ready(events))))
      assertEquals(firstThree + more, b.section(BriefingSectionKind.CALENDAR)!!.lines)
      val spoken = b.spoken!!
      assertTrue(spoken, "$count things on your calendar today, starting with Event 1 at 8:00." in spoken)
    }
  }

  @Test fun aDayOfNineIsCountedInFullWhileHomeKeepsSix() {
    val read = DayData((1..9).map { event(7.0 + it, "Event $it") } + event(30.0, "Tomorrow's thing"), "https://example.test/maya.ics", false)
    val b = BriefingBuilder.build(inputs(personal().withDay(read.allAt(now, utc))))
    assertEquals(listOf("8:00  Event 1", "9:00  Event 2", "10:00  Event 3", "and 6 more"),
        b.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertTrue(b.spoken!!, "9 things on your calendar today" in b.spoken!!)
    assertEquals("Home's cards", (1..6).map { "Event $it" }, read.at(now, utc).events.map { it.title })
  }

  @Test fun theirAllDayEventsLeaveALineForTheNextTimedOneAndHiddenOnesAreOnlyCounted() {
    val events = listOf(event(0.0, "Holiday", allDay = true), event(0.0, "Birthday", allDay = true),
        event(0.0, "Secret trip", private = true, allDay = true),
        event(9.0, "Therapy", private = true), event(15.0, "Gift", private = true))
    val b = BriefingBuilder.build(inputs(personal(hide = true, events = BriefingPart.Ready(events), reminders = emptyList())))
    assertEquals(listOf("All day  Holiday", "All day  Birthday", "9:00  Private", "and 2 more"),
        b.section(BriefingSectionKind.CALENDAR)!!.lines)
    val spoken = b.spoken!!
    assertTrue(spoken, "5 things on your calendar today, starting with Holiday." in spoken)
    listOf("Secret", "Therapy", "Gift").forEach { assertFalse(it, it in b.toString()) }
  }

  @Test fun withoutWhosThereTheHouseholdBriefingIsUnchanged() {
    val b = BriefingBuilder.build(inputs(null))
    assertEquals("Good morning, The Rao family", b.title)
    assertNotNull(b.section(BriefingSectionKind.LIST))
    assertNull(b.section(BriefingSectionKind.REMINDERS))
    assertNull(b.note)
  }

  @Test fun readAloudOffStaysSilent() {
    assertNull(BriefingBuilder.build(inputs(personal(), speak = false)).spoken)
  }

  @Test fun whatBeganYesterdayIsNotReadAsTonight() {
    fun briefing(hide: Boolean) = BriefingBuilder.build(inputs(personal(hide = hide, reminders = emptyList(), events = BriefingPart.Ready(listOf(
        PersonalEvent(midnight - 2 * hour, midnight + 11 * hour, "Night shift", false, null, EventOwner.MINE, private = true))))))
    val alone = briefing(hide = false)
    assertEquals(listOf("Now  Night shift · until 11:00"), alone.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertTrue(alone.spoken!!, "starting with Night shift, which goes on until 11:00." in alone.spoken!!)
    val near = briefing(hide = true)
    assertEquals(listOf("Now  Private · until 11:00"), near.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertTrue(near.spoken!!, "starting with something private, which goes on until 11:00." in near.spoken!!)
    listOf(alone, near).forEach { assertFalse("22:00" in it.toString()) }
  }
}
