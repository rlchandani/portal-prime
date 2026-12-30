/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.settings.BoolSpec
import com.immortal.launcher.settings.CalendarWeekSettings
import com.immortal.launcher.settings.SettingsPresentation
import com.immortal.launcher.settings.SettingsSyncCatalog
import com.immortal.launcher.settings.effectiveScope
import java.io.File
import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** "The coming week": the rows of the sheet behind Home's Calendar card, and its switch. */
class CalendarWeekTest {
  private val utc = TimeZone.getTimeZone("UTC")

  /** A Wednesday. */
  private val now = "2026-12-30T10:00:00Z"

  private fun ms(time: String) = ZonedDateTime.parse(time).toInstant().toEpochMilli()

  private fun event(start: String, end: String = start, title: String = "Event", allDay: Boolean = false, place: String? = null) =
      CalendarFeed.Event(ms(start), ms(end), title, allDay, place)

  private fun week(events: List<CalendarFeed.Event>, at: String = now, use24: Boolean = false,
      zone: TimeZone = utc) = CalendarWeek.of(events, ms(at), use24, zone, Locale.US)

  private fun only(event: CalendarFeed.Event, at: String = now, use24: Boolean = false, zone: TimeZone = utc) =
      week(listOf(event), at, use24, zone = zone).days.single().let { it.label to it.entries.single() }

  // --- which days ---

  @Test fun sevenDaysAreListedInOrderAndTheEighthIsNot() {
    val daily = (0L..8L).map { day ->
      val start = ms("2026-12-30T15:00:00Z") + day * DAY
      CalendarFeed.Event(start, start + HOUR, "Day $day", false)
    }
    val days = week(daily.reversed()).days
    assertEquals(listOf("Today", "Tomorrow", "Friday", "Saturday", "Sunday", "Monday", "Tuesday"), days.map { it.label })
    assertEquals((0..6).map { "Day $it" }, days.flatMap { it.entries }.map { it.title })
  }

  @Test fun aDayWithoutEventsIsLeftOutAndAFinishedEventIsGone() {
    val finished = event("2026-12-30T08:00:00Z", "2026-12-30T09:00:00Z", "Finished")
    val sunday = event("2027-01-03T08:00:00Z", "2027-01-03T09:00:00Z", "Sunday")
    assertEquals(listOf("Sunday"), week(listOf(finished, sunday)).days.map { it.label })
  }

  @Test fun noFiveFortyAndTooManyEvents() {
    fun many(count: Int) = List(count) { event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z", "Same") }
    assertEquals(CalendarWeek.Week(emptyList(), 0), week(emptyList()))
    for (count in listOf(5, 40)) {
      val week = week(many(count))
      assertEquals(count, week.days.single().entries.size)
      assertEquals(0, week.more)
    }
    val crowded = week(many(CalendarWeek.MAX_EVENTS + 7))
    assertEquals(CalendarWeek.MAX_EVENTS, crowded.days.sumOf { it.entries.size })
    assertEquals(7, crowded.more)
  }

  // --- the times ---

  @Test fun aTimedEventHasItsEndInBothClocks() {
    val dentist = event("2026-12-30T15:00:00Z", "2026-12-30T16:30:00Z")
    assertEquals("3:00 PM – 4:30 PM", only(dentist).second.time)
    assertEquals("15:00 – 16:30", only(dentist, use24 = true).second.time)
  }

  @Test fun anEventWithoutAnEndShowsItsStartOnly() =
      assertEquals("3:00 PM", only(event("2026-12-30T15:00:00Z")).second.time)

  @Test fun anEventOverMidnightNamesTheDayItEnds() {
    val party = event("2026-12-31T22:00:00Z", "2027-01-01T01:00:00Z")
    assertEquals("Tomorrow" to "10:00 PM – 1:00 AM Fri", only(party).let { it.first to it.second.time })
    assertEquals("midnight itself needs no day", "10:00 PM – 12:00 AM",
        only(event("2026-12-31T22:00:00Z", "2027-01-01T00:00:00Z")).second.time)
    assertEquals("after midnight only its end is left", "Today" to "Until 1:00 AM",
        only(party, at = "2027-01-01T00:30:00Z").let { it.first to it.second.time })
  }

  @Test fun anEventThatStartedOnAnEarlierDayIsListedTodayUntilItsEnd() {
    val camp = event("2026-12-28T09:00:00Z", "2027-01-01T17:00:00Z")
    assertEquals("Today" to "Until 5:00 PM Fri", only(camp).let { it.first to it.second.time })
    val long = event("2026-12-28T09:00:00Z", "2027-01-08T17:00:00Z")
    assertEquals("a weekday of a later week has its date", "Until 5:00 PM Fri, Jan 8", only(long).second.time)
  }

  @Test fun allDayEventsComeFirstAndSeveralDaysNameTheLastOne() {
    val early = event("2026-12-31T07:00:00Z", "2026-12-31T08:00:00Z", "Early")
    val one = event("2026-12-31T00:00:00Z", "2027-01-01T00:00:00Z", "One day", allDay = true)
    val trip = event("2026-12-31T00:00:00Z", "2027-01-03T00:00:00Z", "Trip", allDay = true)
    val entries = week(listOf(early, one, trip)).days.single().entries
    assertEquals(listOf("One day" to "All-day", "Trip" to "All-day · until Sat", "Early" to "7:00 AM – 8:00 AM"),
        entries.map { it.title to it.time })
    assertEquals("on its last day it is just today", "Today" to "All-day",
        only(trip, at = "2027-01-02T12:00:00Z").let { it.first to it.second.time })
  }

  @Test fun clockChangesKeepDaysAndTimesRight() {
    val zone = TimeZone.getTimeZone("America/Los_Angeles")
    val autumn = "2026-10-31T12:00:00-07:00"
    val late = event("2026-11-01T23:30:00-08:00", "2026-11-01T23:45:00-08:00")
    assertEquals("Tomorrow" to "11:30 PM – 11:45 PM", only(late, autumn, zone = zone).let { it.first to it.second.time })
    val allDay = event("2026-11-01T00:00:00-07:00", "2026-11-02T00:00:00-08:00", allDay = true)
    assertEquals("a day of 25 hours is one day", "All-day", only(allDay, autumn, zone = zone).second.time)
    val seventh = event("2026-11-06T23:59:00-08:00", "2026-11-06T23:59:00-08:00", "In")
    val eighth = event("2026-11-07T00:00:00-08:00", title = "Out")
    assertEquals(listOf("In"), week(listOf(seventh, eighth), autumn, zone = zone).days.flatMap { it.entries }.map { it.title })
    val spring = event("2026-03-07T22:00:00-08:00", "2026-03-08T04:00:00-07:00")
    assertEquals("10:00 PM – 4:00 AM Sun", only(spring, "2026-03-07T12:00:00-08:00", zone = zone).second.time)
  }

  /** Santiago skips 00:00-01:00 on Sunday 6 September 2026: that day begins at 1 AM, the days after it at midnight. */
  @Test fun aClockChangeAtMidnightDoesNotShiftTheDaysAfterIt() {
    val zone = TimeZone.getTimeZone("America/Santiago")
    val sunday = "2026-09-06T12:00:00-03:00"
    val early = event("2026-09-07T00:30:00-03:00", "2026-09-07T00:45:00-03:00", "Early")
    assertEquals("Tomorrow" to "12:30 AM – 12:45 AM", only(early, sunday, zone = zone).let { it.first to it.second.time })
    val eighth = event("2026-09-13T00:30:00-03:00", title = "Next week")
    assertEquals(emptyList<CalendarWeek.Day>(), week(listOf(eighth), sunday, zone = zone).days)
    // The feed adds a day to 1 AM, so this one-day event ends at 1 AM on Monday.
    val allDay = event("2026-09-06T01:00:00-03:00", "2026-09-07T01:00:00-03:00", allDay = true)
    assertEquals("Today" to "All-day", only(allDay, sunday, zone = zone).let { it.first to it.second.time })
    assertEquals("over on Monday", emptyList<CalendarWeek.Day>(),
        week(listOf(allDay), "2026-09-07T00:30:00-03:00", zone = zone).days)
    val saturday = "2026-09-05T12:00:00-04:00"
    assertEquals("Tomorrow" to "All-day", only(allDay, saturday, zone = zone).let { it.first to it.second.time })
  }

  // --- places and private events ---

  @Test fun thePlaceIsShownOnlyWhenThereIsOne() {
    assertEquals("Town hall", only(event("2026-12-30T15:00:00Z", place = " Town hall ")).second.place)
    assertNull(only(event("2026-12-30T15:00:00Z")).second.place)
    assertNull(only(event("2026-12-30T15:00:00Z", place = "  ")).second.place)
  }

  @Test fun aRowIsReadOutAsOneSentence() {
    val withPlace = event("2026-12-30T15:00:00Z", "2026-12-30T16:00:00Z", "Meeting", place = "Town hall")
    assertEquals("Meeting, 3:00 PM to 4:00 PM, Town hall", only(withPlace).second.spoken)
    assertEquals("Meeting, 3:00 PM", only(event("2026-12-30T15:00:00Z", title = "Meeting")).second.spoken)
  }

  @Test fun aPrivateEventAlwaysKeepsOnlyItsTime() {
    val marked = listOf("Private: surprise", "private lesson", "🔒 Surprise", "Surprise #private", "#Private surprise")
    marked.forEach { title ->
      val secret = event("2026-12-30T15:00:00Z", "2026-12-30T16:00:00Z", title, place = "Town hall")
      assertEquals(title, CalendarWeek.Entry("Private", "3:00 PM – 4:00 PM", null, "Private, 3:00 PM to 4:00 PM"),
          only(secret).second)
    }
    val open = event("2026-12-30T17:00:00Z", "2026-12-30T18:00:00Z", "Dinner, not private", place = "Home")
    assertEquals("Dinner, not private" to "Home", only(open).second.let { it.title to it.place })
  }

  /** The shared cards stay composed under a personal Home, so the sheet has to close by this rule. */
  @Test fun aPersonalOrFamilyHomeClosesTheSheet() {
    fun home(view: WhosThereView) = WhosThereHomeView.of(view, emptyList(), guests = false, kids = false, learning = false)
    val url = "https://example.com/a.ics"
    assertTrue(CalendarWeek.opens(true, url, home(WhosThereView.Shared)))
    assertFalse("one person alone", CalendarWeek.opens(true, url, home(WhosThereView.Personal("a", othersNear = false))))
    assertFalse("the family", CalendarWeek.opens(true, url, home(WhosThereView.Family(listOf("a", "b")))))
    assertFalse("switched off", CalendarWeek.opens(false, url, home(WhosThereView.Shared)))
    assertFalse("no calendar", CalendarWeek.opens(true, " ", home(WhosThereView.Shared)))
    assertFalse("no calendar", CalendarWeek.opens(true, null, home(WhosThereView.Shared)))
  }

  /** Guests see the neutral card instead of the calendar, and the sheet lives inside the calendar. */
  @Test fun guestsNeverGetTheSheet() {
    assertEquals(GuestContent.CALENDAR, GuestPolicy.homeWidgetContent(HomeWidgetStore.KIND_CALENDAR))
    val opened = root.walkTopDown().filter { it.extension == "kt" && "CalendarWeekSheet(" in it.readText() }
    assertEquals(setOf("ApprovedHomeCalendar.kt", "CalendarWeekSheet.kt"), opened.map { it.name }.toSet())
  }

  // --- the sheet ---

  @Test fun theSheetFetchesAndLogsNothingAndSurvivesLosingItsEvents() {
    val sheet = source("CalendarWeekSheet.kt")
    assertFalse("no request of its own", "CalendarFeed.read" in sheet || "CalendarFeed.fetch" in sheet)
    assertFalse("titles and places stay out of the log", "Log." in sheet || "println" in sheet)
    assertFalse("the events can go while the sheet closes", "!!" in sheet || ".first()" in sheet)
  }

  /** Off, the card has no click of its own; on, holding it still opens Customize. */
  @Test fun onlyTheSwitchMakesTheCardAButtonAndHoldingItStillCustomizes() {
    val card = source("ApprovedHomeCalendar.kt")
    assertTrue("CalendarWeek.opens(week, url, home)" in card && "if (opens && showWeek) CalendarWeekSheet(" in card)
    assertTrue("if (!opens) Modifier" in card)
    assertTrue("onLongClick = onEnterEdit" in card)
    assertTrue("KIND_CALENDAR -> ApprovedHomeCalendar(modifier, onEnterEdit)" in source("HomeWidgetContent.kt"))
  }

  // --- the switch ---

  @Test fun itIsOffUntilSomebodyTurnsItOn() {
    val context = PrefsPortal().context
    assertFalse(CalendarWeekConfig.load(context).enabled)
    assertEquals(setOf("enabled"), CalendarWeekSettings.domain.apply(context, JSONObject().put("enabled", true)))
    assertTrue(CalendarWeekConfig.load(context).enabled)
  }

  @Test fun theSwitchIsExperimentalOnThisPortalOnlyAndExplainsItself() {
    val spec = CalendarWeekSettings.domain.specs.single() as BoolSpec<*>
    assertSame(FeatureRegistry.CALENDAR_WEEK, spec.feature)
    assertEquals(FeatureStage.EXPERIMENTAL, FeatureRegistry.CALENDAR_WEEK.stage)
    assertNull(FeatureRegistry.CALENDAR_WEEK.evidenceVersion)
    assertFalse(spec.effectiveScope.synced)
    assertTrue("calendarweek.enabled" in SettingsSyncCatalog.NEVER_SYNC)
    assertEquals(SettingsPageIds.CALENDAR, settingsControlHome("calendarweek.enabled"))
    assertEquals(spec.help, SettingsPresentation.conciseHelp("calendarweek", spec.key, spec.help))
    assertTrue("Home reads it in its first frame", CalendarWeekConfig.PREFS in StartupPrefsWarmup.FILES)
  }

  private val root: File
    get() = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }

  private fun source(name: String): String = File(root, name).readText()

  private companion object {
    const val HOUR = 3_600_000L
    const val DAY = 24 * HOUR
  }
}
