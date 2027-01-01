/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.EmptyCoroutineContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A personal Home, the guest texts and the Countdowns tool left open: the right day and the household's clock. */
class RightDayTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val pacific = TimeZone.getTimeZone("America/Los_Angeles")
  private val zoneBefore = TimeZone.getDefault()
  private val localeBefore = Locale.getDefault()

  private val maya = WhosTherePerson("mayaaaaa", "Maya", WhosThereRole.ADULT, 0, 0L)
  private val arjun = WhosTherePerson("arjunaaa", "Arjun", WhosThereRole.ADULT, 1, 0L)

  @Before fun fixedPlace() { TimeZone.setDefault(utc); Locale.setDefault(Locale.US) }
  @After fun restore() { TimeZone.setDefault(zoneBefore); Locale.setDefault(localeBefore) }

  private fun ms(time: String) = ZonedDateTime.parse(time).toInstant().toEpochMilli()

  private fun event(title: String, start: String, end: String, allDay: Boolean = false) =
      PersonalEvent(ms(start), ms(end), title, allDay, null, EventOwner.MINE, private = false)

  private fun day(vararg events: PersonalEvent) = DayData(events.toList(), "https://example.test/calendar.ics", false)

  private fun DayData.titlesAt(now: String, zone: TimeZone = utc) = at(ms(now), zone).events.map { it.title }

  // --- a person's day ---

  @Test fun anEventGoesWhenItIsOverAndTomorrowComesAtMidnightFromOneDownload() {
    val data = day(
        event("Swim", "2026-12-30T14:00:00Z", "2026-12-30T15:00:00Z"),
        event("Film", "2026-12-30T20:00:00Z", "2026-12-30T22:00:00Z"),
        event("Dentist", "2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z"))
    val clock = mutableStateOf(Date(ms("2026-12-30T14:59:00Z")))
    var downloads = 0
    var shown = emptyList<String>()
    HomeComposition().run({
      shown = rememberDayNow(clock, maya, listOf(maya)) { downloads++; data }.events.map { it.title }
    }) { settle ->
      settle()
      assertEquals(listOf("Swim", "Film"), shown)
      for ((minute, titles) in listOf(
          "30T15:01" to listOf("Film"), "30T23:59" to emptyList(), "31T00:00" to listOf("Dentist"))) {
        clock.value = Date(ms("2026-12-$minute:00Z"))
        settle()
        assertEquals(minute, titles, shown)
      }
      assertEquals(1, downloads)
    }
  }

  @Test fun anotherPersonNeverSeesTheDayOfTheOneBefore() {
    val clock = mutableStateOf(Date(ms("2026-12-30T12:00:00Z")))
    val who = mutableStateOf(maya)
    val drawn = mutableListOf<Pair<String, List<String>>>()
    HomeComposition().run({
      val person = who.value
      val now = rememberDayNow(clock, person, listOf(maya, arjun)) {
        day(event("${person.name}'s", "2026-12-30T14:00:00Z", "2026-12-30T15:00:00Z"))
      }
      drawn.add(person.name to now.events.map { it.title })
    }) { settle ->
      settle()
      who.value = arjun
      settle()
    }
    assertEquals("Maya" to listOf("Maya's"), drawn.last { it.first == "Maya" })
    assertEquals("Arjun" to listOf("Arjun's"), drawn.last())
    assertTrue("$drawn", drawn.none { (name, titles) -> titles.any { !it.startsWith(name) } })
  }

  @Test fun afterAFailedDownloadAPersonsDayComesBackWithTheNetwork() {
    val clock = mutableStateOf(Date(ms("2026-12-30T12:00:00Z")))
    val film = day(event("Film", "2026-12-30T20:00:00Z", "2026-12-30T22:00:00Z"))
    var online = false
    var downloads = 0
    var shown = DayData(emptyList(), null, false)
    HomeComposition().run({
      shown = rememberDayNow(clock, maya, listOf(maya)) { downloads++; if (online) film else DayData(emptyList(), film.source, true) }
    }) { settle ->
      settle()
      assertEquals("not again at once", 1, downloads)
      assertTrue(shown.unavailable)
      online = true
      NetworkReturns.note()
      settle()
      assertEquals(2, downloads)
      assertEquals(film.at(clock.value.time), shown)
      NetworkReturns.note()
      settle()
      assertEquals("nothing is downloaded twice", 2, downloads)
    }
  }

  @Test fun aNewVisitToAPersonsHomeAsksAgainAMinuteAfterAFailureAndAQuarterAfterAGoodDay() {
    val clock = mutableStateOf(Date(ms("2026-12-30T12:00:00Z")))
    val active = mutableStateOf(true)
    var online = false
    var downloads = 0
    val home = HomeComposition()
    home.run({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active.value) {
        rememberDayNow(clock, maya, listOf(maya)) { downloads++; DayData(emptyList(), "https://example.test/calendar.ics", !online) }
      }
    }) { settle ->
      suspend fun downloadsAfterAVisitAt(elapsedMs: Long): Int {
        active.value = false
        settle()
        home.elapsed = elapsedMs
        active.value = true
        settle()
        return downloads
      }
      settle()
      assertEquals(1, downloads)
      assertEquals(1, downloadsAfterAVisitAt(59_000L))
      online = true
      assertEquals(2, downloadsAfterAVisitAt(60_000L))
      assertEquals(2, downloadsAfterAVisitAt(60_000L + 14 * 60_000L))
      assertEquals(3, downloadsAfterAVisitAt(60_000L + 15 * 60_000L))
    }
  }

  @Test fun allDayEventsChangePlacesExactlyAtMidnight() {
    val data = day(
        event("Bins", "2026-12-30T00:00:00Z", "2026-12-31T00:00:00Z", allDay = true),
        event("Party", "2026-12-31T00:00:00Z", "2027-01-01T00:00:00Z", allDay = true))
    assertEquals(listOf("Bins"), data.titlesAt("2026-12-30T12:00:00.500Z"))
    assertEquals(listOf("Bins"), data.titlesAt("2026-12-30T23:59:59.999Z"))
    assertEquals(listOf("Party"), data.titlesAt("2026-12-31T00:00:00Z"))
  }

  @Test fun theShortAndTheLongDayEndAtTheirOwnMidnight() {
    val spring = day(
        event("Late", "2026-03-08T23:30:00-07:00", "2026-03-08T23:45:00-07:00"),
        event("Next", "2026-03-09T00:30:00-07:00", "2026-03-09T00:45:00-07:00"))
    val autumn = day(
        event("Late", "2026-11-01T23:30:00-08:00", "2026-11-01T23:45:00-08:00"),
        event("Next", "2026-11-02T00:30:00-08:00", "2026-11-02T00:45:00-08:00"))
    assertEquals(listOf("Late"), spring.titlesAt("2026-03-08T00:30:00-08:00", pacific))
    assertEquals(listOf("Next"), spring.titlesAt("2026-03-09T00:00:00-07:00", pacific))
    assertEquals(listOf("Late"), autumn.titlesAt("2026-11-01T00:30:00-07:00", pacific))
    assertEquals(listOf("Next"), autumn.titlesAt("2026-11-02T00:00:00-08:00", pacific))
  }

  @Test fun eventTimesFollowTheHouseholdsClock() {
    val film = event("Film", "2026-12-30T22:30:00Z", "2026-12-30T23:30:00Z")
    assertEquals("10:30 PM", dayEventTime(film, use24 = false, dayStartMs = ms("2026-12-30T00:00:00Z")))
    assertEquals("22:30", dayEventTime(film, use24 = true, dayStartMs = ms("2026-12-30T00:00:00Z")))
    assertEquals("All day", dayEventTime(film.copy(allDay = true), use24 = false, dayStartMs = ms("2026-12-31T00:00:00Z")))
  }

  @Test fun whatIsStillOnAfterMidnightReadsAsNow() {
    val data = day(event("Visit", "2026-12-30T22:00:00Z", "2026-12-31T11:00:00Z"))
    val clock = mutableStateOf(Date(ms("2026-12-30T23:59:00Z")))
    val drawn = mutableListOf<String>()
    HomeComposition().run({
      val now = rememberDayNow(clock, maya, listOf(maya)) { data }
      now.events.forEach { drawn.add(dayEventTime(it, use24 = false, dayStartMs = now.dayStart)) }
    }) { settle ->
      settle()
      assertEquals("10:00 PM", drawn.last())
      clock.value = Date(ms("2026-12-31T00:00:00Z"))
      settle()
      assertEquals("with Home left open", "Now", drawn.last())
    }
  }

  @Test fun amAndPmGetRoomUnlessTheTitleWouldLoseIt() {
    assertEquals(96f, dayTimeWidthDp(use24 = true, fontScale = 1.3f, availableDp = 600f), 0.01f)
    assertEquals(112f, dayTimeWidthDp(use24 = false, fontScale = 1f, availableDp = 266f), 0.01f)
    assertEquals(145.6f, dayTimeWidthDp(use24 = false, fontScale = 1.3f, availableDp = 600f), 0.01f)
    // The turned small Portal with large text: AM/PM goes under the time.
    assertEquals(96f, dayTimeWidthDp(use24 = false, fontScale = 1.3f, availableDp = 266f), 0.01f)
  }

  // --- guests ---

  @Test fun theGuestLabelFollowsTheHouseholdsClock() {
    val state = GuestModeState(active = true, untilMs = ms("2027-01-02T23:00:00Z"))
    assertEquals("Until Sat 11:00 PM", guestUntilLabel(state, use24 = false, zone = utc, locale = Locale.US))
    assertEquals("Until Sat 23:00", guestUntilLabel(state, use24 = true, zone = utc, locale = Locale.US))
    assertEquals("Until you end it", guestUntilLabel(state.copy(untilMs = null), use24 = false))
  }

  // --- Tools › Countdowns ---

  @Test fun theDaysToGoAreCountedAgainWhenTheDayTurns() {
    val saved = listOf(
        CountdownConfig.Event(1L, "Trip", "", month = 1, day = 2, year = 2027),
        CountdownConfig.Event(2L, "Party", "", month = 12, day = 31, year = 2026))
    val now = mutableStateOf(ms("2026-12-30T23:59:00Z"))
    var shown: List<Pair<String, Int?>>? = null
    HomeComposition().run({
      shown = rememberCountdownDays(saved, resume = 0, day = WallClockDay.of(now.value, utc), worker = EmptyCoroutineContext) {
        Calendar.getInstance(utc).apply { timeInMillis = now.value }
      }?.map { it.first.label to it.second }
    }) { settle ->
      settle()
      assertEquals(listOf("Party" to 1, "Trip" to 3), shown)
      now.value = ms("2026-12-31T00:00:00Z")
      settle()
      assertEquals(listOf("Party" to 0, "Trip" to 2), shown)
    }
  }

  /** The order of the settings page ([CountdownConfig.sorted]), with the dates that need a look at the very end. */
  @Test fun datesThatAreOverGoBelowTheComingOnesAlsoAtMidnight() {
    val saved = listOf(
        CountdownConfig.Event(1L, "Camp", "", month = 6, day = 14, year = 2026),
        CountdownConfig.Event(2L, "Unreadable", "", month = 2, day = 30, year = 2027),
        CountdownConfig.Event(3L, "Swim", "", month = 12, day = 28, year = 2026),
        CountdownConfig.Event(4L, "Trip", "", month = 12, day = 31, year = 2026),
        CountdownConfig.Event(5L, "Party", "", month = 12, day = 30, year = 2026))
    val now = mutableStateOf(ms("2026-12-30T23:59:00Z"))
    var shown: List<Pair<String, Int?>>? = null
    HomeComposition().run({
      shown = rememberCountdownDays(saved, resume = 0, day = WallClockDay.of(now.value, utc), worker = EmptyCoroutineContext) {
        Calendar.getInstance(utc).apply { timeInMillis = now.value }
      }?.map { it.first.label to it.second }
    }) { settle ->
      settle()
      assertEquals(listOf("Party" to 0, "Trip" to 1, "Swim" to -2, "Camp" to -199, "Unreadable" to null), shown)
      now.value = ms("2026-12-31T00:00:00Z")
      settle()
      assertEquals(listOf("Trip" to 0, "Party" to -1, "Swim" to -3, "Camp" to -200, "Unreadable" to null), shown)
    }
  }
}
