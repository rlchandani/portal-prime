/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The pure briefing builder: sections and spoken text for the shapes a real morning takes. */
class BriefingBuilderTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val hour = 3_600_000L
  /** Tuesday 17 November 2026, 07:05 UTC. */
  private val now = 1_794_899_100_000L
  private val midnight = now - 7 * hour - 5 * 60_000L

  private fun inputs(
      weather: BriefingPart<BriefingWeather?> = BriefingPart.Ready(BriefingWeather(12, 2, 15, 6, 20)),
      events: BriefingPart<List<CalendarFeed.Event>?> = BriefingPart.Ready(emptyList()),
      list: List<String> = emptyList(),
      timers: List<BriefingTimer> = emptyList(),
      routines: List<BriefingRoutine> = emptyList(),
      speak: Boolean = true,
      quiet: Boolean = false,
  ) = BriefingInputs(nowMs = now, zone = utc, locale = Locale.US, use24Hour = true, greeting = "Good morning",
      name = "Sam", weather = weather, events = events, listItems = list, timers = timers, routines = routines,
      speakOn = speak, quiet = quiet)

  private fun event(startHour: Double, title: String, allDay: Boolean = false, lengthHours: Long = 1) =
      CalendarFeed.Event(midnight + (startHour * hour).toLong(), midnight + (startHour * hour).toLong() + lengthHours * hour,
          title, allDay)

  private fun Briefing.section(kind: BriefingSectionKind) = sections.firstOrNull { it.kind == kind }

  @Test fun greetingCarriesNameTimeAndDay() {
    val b = BriefingBuilder.build(inputs())
    assertEquals("Good morning, Sam", b.title)
    assertEquals("7:05 · Tuesday, November 17", b.subtitle)
  }

  @Test fun weatherShowsNowHighLowAndRain() {
    val w = BriefingBuilder.build(inputs()).section(BriefingSectionKind.WEATHER)!!
    assertEquals(listOf("12° now · Partly cloudy", "High 15° · Low 6°", "20% chance of rain"), w.lines)
    assertFalse(w.muted)
  }

  @Test fun noWeather_saysSoAndIsLeftOutOfTheSpeech() {
    val b = BriefingBuilder.build(inputs(weather = BriefingPart.Ready(null)))
    val w = b.section(BriefingSectionKind.WEATHER)!!
    assertTrue(w.muted)
    assertEquals(listOf("Weather isn't available right now"), w.lines)
    assertFalse(b.spoken!!.contains("degrees"))
    assertTrue(b.complete)
  }

  @Test fun weatherWithoutForecast_skipsHighLowAndRain() {
    val w = BriefingBuilder.build(inputs(weather = BriefingPart.Ready(BriefingWeather(3, 61)))).section(BriefingSectionKind.WEATHER)!!
    assertEquals(listOf("3° now · Rain"), w.lines)
  }

  @Test fun guestModeLeavesOutTheCalendarTheListAndAnybodysPersonalBriefing() {
    val mine = BriefingPersonalInputs("Maya", hidePrivate = false,
        events = BriefingPart.Ready(emptyList()), reminders = listOf("Call the bank"))
    val full = inputs(events = BriefingPart.Ready(listOf(event(9.0, "Dentist"))), list = listOf("Milk"),
        timers = listOf(BriefingTimer("Oven", "Kitchen", 60_000L, false))).copy(personal = mine)
    val b = BriefingBuilder.build(full.forGuests { true })
    assertEquals(listOf(BriefingSectionKind.WEATHER, BriefingSectionKind.TIMERS), b.sections.map { it.kind })
    val everything = b.sections.flatMap { it.lines }.joinToString() + b.title + b.subtitle + b.spoken + b.note
    listOf("Dentist", "Milk", "Maya", "bank", "calendar", "list").forEach { assertFalse("$it in $everything", it in everything) }
    assertTrue(b.spoken!!.contains("12 degrees"))
    assertEquals("the same inputs come back when the guests leave", full, full.forGuests { false })
  }

  @Test fun guestModeDoesNotWaitForTheCalendarItWillNotShow() {
    val b = BriefingBuilder.build(inputs(events = BriefingPart.Loading).forGuests { it == GuestContent.CALENDAR })
    assertTrue(b.complete)
    assertTrue("only what is hidden goes", b.sections.any { it.kind == BriefingSectionKind.LIST })
  }

  @Test fun emptyCalendar_saysNothingToday() {
    val b = BriefingBuilder.build(inputs())
    assertEquals(listOf("Nothing on the calendar today"), b.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertTrue(b.spoken!!.contains("Nothing on the calendar today."))
  }

  private fun read(events: List<CalendarFeed.Event>, unavailable: Boolean): Briefing =
      BriefingBuilder.build(inputs().withCalendar(CalendarFeed.Result(events, unavailable)))

  @Test fun aGoodReadWithoutEvents_saysNothingToday() {
    val b = read(emptyList(), unavailable = false)
    assertEquals(listOf("Nothing on the calendar today"), b.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertTrue(b.spoken!!, b.spoken!!.endsWith("Nothing on the calendar today."))
  }

  @Test fun aCalendarThatCannotBeRead_isNeverNothingToday() {
    // The second has only events of an earlier read, none of them left today.
    for (events in listOf(emptyList(), listOf(event(6.0, "Already over"), event(30.0, "Tomorrow's thing")))) {
      val b = read(events, unavailable = true)
      val c = b.section(BriefingSectionKind.CALENDAR)!!
      assertEquals(listOf("Couldn't read the calendar"), c.lines)
      assertTrue(c.muted)
      assertTrue(b.spoken!!, b.spoken!!.endsWith("I couldn't read the calendar."))
      assertFalse(b.spoken!!, "Nothing on" in b.spoken!!)
      assertTrue(b.complete)
    }
  }

  @Test fun eventsOfAnEarlierRead_areShownAndSpokenAsUsual() {
    val events = listOf(event(9.5, "Dentist"))
    assertEquals(read(events, unavailable = false), read(events, unavailable = true))
    assertEquals(listOf("9:30  Dentist"), read(events, unavailable = true).section(BriefingSectionKind.CALENDAR)!!.lines)
  }

  @Test fun withoutACalendarNothingCouldNotBeRead() {
    val none = inputs().withCalendar(null)
    assertEquals(BriefingPart.Ready(null), none.events)
    assertFalse("alendar" in BriefingBuilder.build(none).spoken!!)
    // While guests are here not even that it couldn't be read.
    val guests = BriefingBuilder.build(inputs().withCalendar(CalendarFeed.Result(emptyList(), true)).forGuests { true })
    assertNull(guests.section(BriefingSectionKind.CALENDAR))
    assertFalse("alendar" in guests.spoken!!)
  }

  @Test fun theLoaderTellsAFailedReadFromNoCalendar() {
    val portal = PrefsPortal()
    assertNull(BriefingLoader.events(portal.context, now) { _, _ -> error("nothing to read") })
    portal.prefs("immortal_screensaver").edit().putString("calendar_url", "https://example.test/family.ics").commit()
    val kept = CalendarFeed.Result(listOf(event(9.5, "Dentist")), unavailable = true)
    assertEquals(kept, BriefingLoader.events(portal.context, now) { _, _ -> kept })
    Mockito.mockStatic(Log::class.java).use {
      assertEquals(CalendarFeed.Result(emptyList(), unavailable = true),
          BriefingLoader.events(portal.context, now) { _, _ -> error("broken") })
    }
  }

  @Test fun noCalendarAdded_pointsToSettings() {
    val c = BriefingBuilder.build(inputs(events = BriefingPart.Ready(null))).section(BriefingSectionKind.CALENDAR)!!
    assertTrue(c.muted)
    assertTrue(c.lines.single().startsWith("No calendar added"))
  }

  @Test fun calendar_showsNextThreeOfTodayOnly_allDayFirst() {
    val events = listOf(
        event(6.0, "Already over"), event(9.5, "Dentist"), event(0.0, "Bin day", allDay = true, lengthHours = 24),
        event(13.0, "Lunch"), event(18.0, "Football"), event(30.0, "Tomorrow's thing"))
    val c = BriefingBuilder.build(inputs(events = BriefingPart.Ready(events))).section(BriefingSectionKind.CALENDAR)!!
    assertEquals(listOf("All day  Bin day", "9:30  Dentist", "13:00  Lunch", "and 1 more"), c.lines)
  }

  private fun day(events: List<CalendarFeed.Event>): Briefing = BriefingBuilder.build(inputs(events = BriefingPart.Ready(events)))

  private fun allDay(title: String) = event(0.0, title, allDay = true, lengthHours = 24)

  @Test fun everyEventOfTodayIsCountedOnThePageAndAloud() {
    val firstThree = listOf("8:00  Event 1", "9:00  Event 2", "10:00  Event 3")
    // Neither what is over nor tomorrow counts.
    val others = listOf(event(6.0, "Already over"), event(30.0, "Tomorrow's thing"))
    for ((count, more) in listOf(3 to emptyList<String>(), 4 to listOf("and 1 more"), 9 to listOf("and 6 more"))) {
      val b = day(others + (1..count).map { event(7.0 + it, "Event $it") })
      assertEquals(firstThree + more, b.section(BriefingSectionKind.CALENDAR)!!.lines)
      assertTrue(b.spoken!!, b.spoken!!.endsWith("$count things on the calendar today, starting with Event 1 at 8:00."))
    }
  }

  @Test fun allDayEventsLeaveALineForTheNextTimedOne() {
    val days = listOf(allDay("School holiday"), allDay("Birthday"), allDay("Bin day"))
    val b = day(days + event(11.0, "Lunch") + event(9.0, "Dentist"))
    assertEquals(listOf("All day  School holiday", "All day  Birthday", "9:00  Dentist", "and 2 more"),
        b.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertTrue(b.spoken!!, b.spoken!!.endsWith("5 things on the calendar today, starting with School holiday."))
    assertEquals("nothing timed is left: all three lines are theirs",
        listOf("All day  School holiday", "All day  Birthday", "All day  Bin day"),
        day(days + event(6.0, "Already over")).section(BriefingSectionKind.CALENDAR)!!.lines)
  }

  @Test fun privateEventsBeyondTheThirdAreOnlyCounted() {
    val b = day((1..3).map { event(7.0 + it, "Event $it") } + event(15.0, "Private: surprise") + event(16.0, "Gift #private"))
    assertEquals("and 2 more", b.section(BriefingSectionKind.CALENDAR)!!.lines.last())
    assertTrue(b.spoken!!, "5 things on the calendar today" in b.spoken!!)
    listOf("surprise", "Gift").forEach { assertFalse(it, it in b.toString()) }
  }

  @Test fun eventUnderWayNow_stillShows() {
    val c = BriefingBuilder.build(inputs(events = BriefingPart.Ready(listOf(event(6.5, "Run")))))
        .section(BriefingSectionKind.CALENDAR)!!
    assertEquals(listOf("6:30  Run"), c.lines)
  }

  @Test fun longList_countsAllNamesFirstThree() {
    val items = (1..12).map { "Item $it" }
    val b = BriefingBuilder.build(inputs(list = items))
    assertEquals(listOf("12 items to get", "Item 1", "Item 2", "Item 3", "and 9 more"),
        b.section(BriefingSectionKind.LIST)!!.lines)
    assertTrue(b.spoken!!.contains("The shared list has 12 items: Item 1, Item 2 and Item 3, and more."))
  }

  @Test fun shortList_hasNoMoreLine() {
    val l = BriefingBuilder.build(inputs(list = listOf("Milk"))).section(BriefingSectionKind.LIST)!!
    assertEquals(listOf("1 item to get", "Milk"), l.lines)
  }

  @Test fun emptyList_isMuted() {
    assertTrue(BriefingBuilder.build(inputs()).section(BriefingSectionKind.LIST)!!.muted)
  }

  @Test fun timers_onlyWhenRunning_soonestFirst() {
    assertNull(BriefingBuilder.build(inputs()).section(BriefingSectionKind.TIMERS))
    val t = BriefingBuilder.build(inputs(timers = listOf(
        BriefingTimer("Bread", "Kitchen", 65 * 60_000L, paused = false),
        BriefingTimer("Eggs", "Kitchen", 4 * 60_000L - 1, paused = false),
        BriefingTimer("Tea", "", 30_000L, paused = true))))
    assertEquals(listOf("Tea · Paused, less than a minute left", "Eggs · 4 min left · Kitchen",
        "Bread · 1 hr 5 min left · Kitchen"), t.section(BriefingSectionKind.TIMERS)!!.lines)
    assertTrue(t.spoken!!.contains("3 timers are set"))
  }

  @Test fun routine_firstOfTheMorningOnly() {
    val routines = listOf(BriefingRoutine("Bedtime", 19 * 60), BriefingRoutine("School run", 8 * 60),
        BriefingRoutine("Breakfast", 7 * 60 + 30))
    val b = BriefingBuilder.build(inputs(routines = routines))
    assertEquals(listOf("Breakfast at 7:30"), b.section(BriefingSectionKind.ROUTINE)!!.lines)
    assertNull(BriefingBuilder.build(inputs(routines = listOf(routines[0]))).section(BriefingSectionKind.ROUTINE))
  }

  @Test fun quietHours_neverSpeak() {
    val b = BriefingBuilder.build(inputs(quiet = true, list = listOf("Milk")))
    assertNull(b.spoken)
    assertEquals(3, b.sections.size) // weather, calendar, list: the card itself is unchanged
  }

  @Test fun readAloudOff_neverSpeaks() {
    assertNull(BriefingBuilder.build(inputs(speak = false)).spoken)
  }

  @Test fun spokenSummary_readsNaturally() {
    val b = BriefingBuilder.build(inputs(events = BriefingPart.Ready(listOf(event(9.5, "Dentist")))))
    assertEquals("Good morning, Sam. It's 7:05. It's 12 degrees and partly cloudy, with a high of 15 and a low of 6." +
        " Chance of rain: 20 percent. One thing on the calendar today, starting with Dentist at 9:30.", b.spoken)
  }

  @Test fun privateEvent_keepsItsTimeButIsNeitherShownNorSpoken() {
    val timed = BriefingBuilder.build(inputs(events = BriefingPart.Ready(listOf(event(9.5, "Private: surprise"), event(13.0, "Lunch")))))
    assertEquals(listOf("9:30  Private", "13:00  Lunch"), timed.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertTrue(timed.spoken!!, timed.spoken!!.endsWith("2 things on the calendar today, starting with something private at 9:30."))
    val allDay = BriefingBuilder.build(inputs(events = BriefingPart.Ready(
        listOf(event(0.0, "Surprise #private", allDay = true, lengthHours = 24)))))
    assertEquals(listOf("All day  Private"), allDay.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertTrue(allDay.spoken!!, allDay.spoken!!.endsWith("starting with something private."))
  }

  @Test fun stillLoading_showsCheckingAndIsIncomplete() {
    val b = BriefingBuilder.build(inputs(weather = BriefingPart.Loading, events = BriefingPart.Loading))
    assertFalse(b.complete)
    assertEquals(listOf("Checking the weather…"), b.section(BriefingSectionKind.WEATHER)!!.lines)
    assertEquals(listOf("Checking your calendar…"), b.section(BriefingSectionKind.CALENDAR)!!.lines)
    assertNotNull(b.spoken) // the host waits for complete (or a timeout) before reading it
  }

  @Test fun blankGreeting_fallsBackAndNoNameDropsComma() {
    assertEquals("Good morning", BriefingCopy.greeting("  ", ""))
    assertEquals("Morning, Ana", BriefingCopy.greeting("Morning!", " Ana "))
  }

  @Test fun twelveHourClock() {
    assertEquals("7:30 AM", BriefingCopy.clockOfMinute(7 * 60 + 30, use24Hour = false))
    assertEquals("12:00 PM", BriefingCopy.clockOfMinute(12 * 60, use24Hour = false))
    assertEquals("12:15 AM", BriefingCopy.clockOfMinute(15, use24Hour = false))
  }

  @Test fun whatBeganYesterdayIsNotReadAsTonight() {
    val b = BriefingBuilder.build(inputs(events = BriefingPart.Ready(listOf(
        event(-2.0, "Visit", lengthHours = 13), event(9.0, "Dentist")))))
    assertEquals(listOf("Now  Visit · until 11:00", "9:00  Dentist"), b.section(BriefingSectionKind.CALENDAR)!!.lines)
    val spoken = b.spoken!!
    assertTrue(spoken, "2 things on the calendar today, starting with Visit, which goes on until 11:00." in spoken)
    assertFalse(spoken, "22:00" in spoken)
  }

  @Test fun theEndOfWhatBeganYesterdayHasItsDay() {
    fun line(hours: Long) = BriefingBuilder.build(inputs(events = BriefingPart.Ready(listOf(
        event(-2.0, "Private: visit", lengthHours = hours))))).section(BriefingSectionKind.CALENDAR)!!.lines.single()
    assertEquals("Now  Private · until 0:00", line(26))
    assertEquals("Now  Private · until tomorrow, 9:00", line(35))
    assertEquals("Now  Private · until Fri 9:00", line(83))
    assertEquals("Now  Private · until Nov 25, 9:00", line(203))
  }
}
