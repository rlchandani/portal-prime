/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import java.io.File
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** Home left open over midnight: the same downloaded events, read by a clock that moves on. */
class HomeAfterMidnightTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val pacific = TimeZone.getTimeZone("America/Los_Angeles")

  private fun ms(time: String) = ZonedDateTime.parse(time).toInstant().toEpochMilli()

  private fun event(start: String, end: String, title: String = "Event", allDay: Boolean = false, place: String? = null) =
      CalendarFeed.Event(ms(start), ms(end), title, allDay, place)

  private fun card(vararg events: CalendarFeed.Event, unavailable: Boolean = false) =
      HomeCalendarState.of(URL, CalendarFeed.Result(events.toList(), unavailable))

  private fun HomeCalendarState.rowsAt(now: Long, zone: TimeZone = utc) =
      HomePresentationCalendar.prepare(events, now, true, zone, Locale.US)

  private fun HomeCalendarState.linesAt(now: String, zone: TimeZone = utc) =
      rowsAt(ms(now), zone).map { "${it.title}: ${it.kicker}" }

  // --- the Calendar card ---

  @Test fun theOpenCardFollowsTheClockAndRedrawsOnlyWhenARowChanges() {
    val state = card(
        event("2026-12-30T23:00:00Z", "2026-12-30T23:58:00Z", "Film"),
        event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z", "Dentist"))
    val clock = mutableStateOf(Date(ms("2026-12-30T23:56:00Z")))
    val drawn = mutableListOf<List<String>>()
    HomeComposition().run({
      drawn.add(rememberByMinute(clock, state.events) { state.rowsAt(it) }.value.map { "${it.title}: ${it.kicker}" })
    }) { settle ->
      settle()
      for (minute in listOf("30T23:57", "30T23:58", "30T23:59", "31T00:00", "31T00:01")) {
        clock.value = Date(ms("2026-12-$minute:00Z"))
        settle()
      }
    }
    assertEquals(listOf(
        listOf("Film: Today · 23:00", "Dentist: Tomorrow · 09:00"),
        listOf("Dentist: Tomorrow · 09:00"),
        listOf("Dentist: Today · 09:00")), drawn)
  }

  @Test fun aNewDownloadIsShownWithoutWaitingForTheNextMinute() {
    val clock = mutableStateOf(Date(ms("2026-12-30T12:00:00Z")))
    val state = mutableStateOf(card())
    var drawn = listOf("nothing composed")
    HomeComposition().run({
      val current = state.value
      drawn = rememberByMinute(clock, current.events) { current.rowsAt(it) }.value.map { it.title }
    }) { settle ->
      settle()
      assertEquals(emptyList<String>(), drawn)
      state.value = card(event("2026-12-30T15:00:00Z", "2026-12-30T16:00:00Z", "Tea"))
      settle()
      assertEquals(listOf("Tea"), drawn)
    }
  }

  @Test fun theDayTurnsAtMidnightOnBothClockChangeNights() {
    // Into the short day, then out of it; the same for the long one.
    for ((before, after, start) in listOf(
        Triple("2026-03-07T23:59:59-08:00", "2026-03-08T00:00:00-08:00", "2026-03-08T09:00:00-07:00"),
        Triple("2026-03-08T23:59:59-07:00", "2026-03-09T00:00:00-07:00", "2026-03-09T09:00:00-07:00"),
        Triple("2026-10-31T23:59:59-07:00", "2026-11-01T00:00:00-07:00", "2026-11-01T09:00:00-08:00"),
        Triple("2026-11-01T23:59:59-08:00", "2026-11-02T00:00:00-08:00", "2026-11-02T09:00:00-08:00"))) {
      val state = card(CalendarFeed.Event(ms(start), ms(start) + 3_600_000L, "Swim", false))
      assertEquals(before, listOf("Swim: Tomorrow · 09:00"), state.linesAt(before, pacific))
      assertEquals(after, listOf("Swim: Today · 09:00"), state.linesAt(after, pacific))
      assertFalse(after, WallClockDay.of(ms(before), pacific) == WallClockDay.of(ms(after), pacific))
    }
  }

  /** Beirut's clock goes from 00:00 to 01:00, so that Sunday begins at 1 AM. */
  @Test fun aDayThatBeginsAtOneDoesNotShiftTheDaysAfterIt() {
    val beirut = TimeZone.getTimeZone("Asia/Beirut")
    val now = "2026-03-29T12:00:00+03:00"
    val early = event("2026-03-31T00:30:00+03:00", "2026-03-31T01:30:00+03:00", "Flight")
    assertEquals(listOf("Flight: Tuesday · 00:30"), card(early).linesAt(now, beirut))
    val monday = event("2026-03-30T09:00:00+03:00", "2026-03-30T10:00:00+03:00")
    assertEquals("Tomorrow · 09:00", prepareTodayCalendarState(URL, CalendarFeed.Result(listOf(monday)), ms(now), true,
        beirut, Locale.US).kicker)
  }

  @Test fun allDayEventsChangePlacesAtMidnight() {
    val state = card(
        event("2026-12-30T00:00:00Z", "2026-12-31T00:00:00Z", "Bins", allDay = true),
        event("2026-12-31T00:00:00Z", "2027-01-01T00:00:00Z", "New Year's Eve", allDay = true))
    assertEquals(listOf("Bins: Today · All-day", "New Year's Eve: Tomorrow · All-day"), state.linesAt("2026-12-30T23:59:00Z"))
    assertEquals(listOf("New Year's Eve: Today · All-day"), state.linesAt("2026-12-31T00:00:00Z"))
  }

  @Test fun withTheNetworkOffTheSavedEventsStillMoveOn() {
    val state = card(event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z", "Dentist"), unavailable = true)
    assertEquals(listOf("Dentist: Today · 09:00"), state.linesAt("2026-12-31T00:00:00Z"))
    assertTrue(state.showsUnavailable(state.rowsAt(ms("2026-12-31T00:00:00Z"))))
    assertEquals(emptyList<String>(), state.linesAt("2026-12-31T10:00:00Z"))
  }

  @Test fun aNewTryAfterAFailureSaysLoadingOnlyWhenThereIsNothingToShow() {
    val row = HomePresentationCalendar.Row("k", "Dentist", "Today · 09:00")
    val failed = HomeCalendarState(URL, unavailable = true)
    assertTrue(failed.showsUnavailable(emptyList()))
    assertFalse(failed.copy(refreshing = true).showsUnavailable(emptyList()))
    assertTrue(failed.copy(refreshing = true).showsUnavailable(listOf(row)))
    assertFalse(HomeCalendarState(URL).showsUnavailable(listOf(row)))
  }

  /** The whole kept state, not only the rows: it outlives the download now. */
  @Test fun aPrivateTitleOrPlaceIsNotEvenKept() {
    val state = card(
        event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z", "Private: surprise", place = "Town hall"),
        event("2026-12-31T11:00:00Z", "2026-12-31T12:00:00Z", "surprise #private", place = "Town hall"))
    for (now in listOf("2026-12-30T23:59:00Z", "2026-12-31T00:00:00Z")) {
      val rows = state.rowsAt(ms(now))
      assertEquals(listOf("Private", "Private"), rows.map { it.title })
      assertFalse("surprise" in "$state $rows" || "Town hall" in "$state $rows")
    }
    val week = CalendarWeek.of(state.events, ms("2026-12-31T00:00:00Z"), true, utc, Locale.US)
    assertEquals(listOf("Private", "Private"), week.days.flatMap { it.entries }.map { it.title })
  }

  // --- another zone, a hidden Home ---

  @Test fun aNewTimeZoneReadsTheFeedAgainAndTheClockAloneDoesNot() = inZone("America/Los_Angeles") {
    val clock = mutableStateOf(Date(ms("2026-12-30T12:00:00Z")))
    val reads = mutableListOf<String>()
    var shown = ""
    HomeComposition().run({
      shown = produceHomeCalendar("", URL, rememberZoneId(clock), 0, none = { "none" }, reading = { held, _ -> held },
          failed = { false }) { _, first ->
        "${TimeZone.getDefault().id} $first".also { reads.add(it) }
      }.value
    }) { settle ->
      settle()
      clock.value = Date(ms("2026-12-30T12:01:00Z"))
      settle()
      assertEquals(listOf("America/Los_Angeles true"), reads)
      TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
      clock.value = Date(ms("2026-12-30T12:01:20Z"))
      settle()
      assertEquals(listOf("America/Los_Angeles true", "Europe/Berlin true"), reads)
      assertEquals("Europe/Berlin true", shown)
    }
  }

  /** Why the feed is read again: the same all-day event is another span of time. */
  @Test fun anAllDayEventBelongsToTheZoneItWasReadIn() {
    val ics = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART;VALUE=DATE:20261231\nDTEND;VALUE=DATE:20270101\nSUMMARY:Party\nEND:VEVENT\nEND:VCALENDAR"
    val now = ms("2026-12-30T12:00:00Z")
    fun start(zone: String): Long {
      var at = 0L
      inZone(zone) { at = CalendarFeed.parse(ics, now).single().startMillis }
      return at
    }
    assertEquals(ms("2026-12-31T00:00:00-08:00"), start("America/Los_Angeles"))
    assertEquals(ms("2026-12-31T00:00:00+01:00"), start("Europe/Berlin"))
  }

  @Test fun theClockRestsWhileHomeIsHidden() {
    val context = Mockito.mock(Context::class.java)
    val active = mutableStateOf(false)
    var registered = 0
    Mockito.mockConstruction(IntentFilter::class.java).use {
      Mockito.mockStatic(ContextCompat::class.java).use { compat ->
        compat.`when`<Intent?> {
          ContextCompat.registerReceiver(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt())
        }.thenAnswer { registered++; null }
        HomeComposition().run({
          CompositionLocalProvider(LocalContext provides context, LocalApprovedLauncherPageActive provides active.value) {
            rememberHomeClock()
          }
        }) { settle ->
          settle()
          assertEquals("hidden", 0, registered)
          active.value = true
          settle()
          assertEquals("shown", 1, registered)
          Mockito.verify(context, Mockito.never()).unregisterReceiver(Mockito.any())
          active.value = false
          settle()
          Mockito.verify(context).unregisterReceiver(Mockito.any())
        }
      }
    }
  }

  // --- the Today card ---

  private fun today(vararg events: CalendarFeed.Event, unavailable: Boolean = false) =
      TodayCalendarRead.of(URL, CalendarFeed.Result(events.toList(), unavailable))

  private fun TodayCalendarRead.stateAt(now: String) = at(ms(now), true, utc, Locale.US)

  @Test fun todaysNextEventFollowsTheClock() {
    val read = today(
        event("2026-12-30T23:00:00Z", "2026-12-30T23:58:00Z", "Film"),
        event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z", "Dentist"))
    fun line(now: String) = read.stateAt(now).let { "${it.event?.title}: ${it.kicker}" }
    assertEquals("Film: Today · 23:00", line("2026-12-30T23:57:00Z"))
    assertEquals("Dentist: Tomorrow · 09:00", line("2026-12-30T23:58:00Z"))
    assertEquals("Dentist: Today · 09:00", line("2026-12-31T00:00:00Z"))
    assertEquals("No upcoming events", read.stateAt("2026-12-31T10:00:00Z").message)
  }

  @Test fun todayKeepsItsMessagesWhileItReads() {
    val now = "2026-12-31T00:00:00Z"
    assertEquals("Add your calendar", TodayCalendarRead().stateAt(now).message)
    assertEquals("Loading calendar…", TodayCalendarRead(URL, refreshing = true).stateAt(now).message)
    val saved = today(event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z"), unavailable = true).copy(refreshing = true)
    assertEquals("Saved event · Until 10:00", saved.stateAt(now).detail)
    assertTrue(saved.stateAt(now).refreshing)
  }

  @Test fun todayDoesNotEvenKeepAPrivateTitleOrPlace() {
    val read = today(event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z", "Private: surprise", place = "Town hall"))
    val state = read.stateAt("2026-12-31T00:00:00Z")
    assertEquals("Private", state.event?.title)
    assertFalse("surprise" in "$read $state" || "Town hall" in "$read $state")
  }

  @Test fun theCountdownIsReadAgainWhenTheDayTurnsAndOnlyThen() {
    val trip = CountdownConfig.Event(1L, "Trip", "", month = 12, day = 31, year = 2026)
    val clock = mutableStateOf(Date(ms("2026-12-30T23:58:00Z")))
    val read = mutableListOf<String>()
    HomeComposition().run({
      val day = rememberByMinute(clock) { WallClockDay.of(it, utc) }.value
      LaunchedEffect(day) {
        read.add(trip.phrase(Calendar.getInstance(utc).apply { time = clock.value }))
      }
    }) { settle ->
      settle()
      for (minute in listOf("30T23:59", "31T00:00", "31T00:01")) {
        clock.value = Date(ms("2026-12-$minute:00Z"))
        settle()
      }
    }
    assertEquals(listOf("tomorrow", "today"), read)
  }

  // --- the weather of the Today card ---

  /** Counts the reads of [read] on a page that is left right after the first and shown again [backAfterMs] later. */
  private fun readsWhenBackAfter(backAfterMs: Long, read: @Composable (load: () -> Unit) -> Unit): Int {
    var reads = 0
    val active = mutableStateOf(true)
    val home = HomeComposition()
    home.run({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active.value) { read { reads++ } }
    }) { settle ->
      settle()
      active.value = false
      settle()
      home.elapsed = backAfterMs
      active.value = true
      settle()
    }
    return reads
  }

  /** Sun times whose place has its midnight [leftMs] from now, to the second. */
  private fun sunEndingIn(leftMs: Long): Weather.SunTimes {
    val now = System.currentTimeMillis()
    val offset = Math.floorMod(-((now + leftMs) / 1000), 86_400L).toInt()
    return Weather.SunTimes(now - 3_600_000L, now, offset)
  }

  /** Both are good for half an hour, so only their own end can make the second read due after eleven minutes. */
  @Test fun sunTimesAndForecastAreDueWhenTheirDayEnds() {
    val minute = 60_000L
    val now = System.currentTimeMillis()
    val clock = mutableStateOf(Date(now))
    val forecast = Weather.Forecast(emptyList(), emptyList(), endsAt = now + 10 * minute)
    for ((backAfter, reads) in listOf(5 * minute to 1, 11 * minute to 2)) {
      assertEquals("sun", reads, readsWhenBackAfter(backAfter) { load -> homeSunTimes(clock) { load(); sunEndingIn(10 * minute) } })
      assertEquals("forecast", reads, readsWhenBackAfter(backAfter) { load -> homeDayForecast("celsius") { load(); forecast } })
    }
  }

  @Test fun offlineAfterMidnightYesterdaysSunTimesStayUp() {
    val clock = mutableStateOf(Date(System.currentTimeMillis()))
    val active = mutableStateOf(true)
    val yesterday = sunEndingIn(600_000L)
    var online = true
    var failed = 0
    var shown: Weather.SunTimes? = null
    val home = HomeComposition()
    home.run({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active.value) {
        shown = homeSunTimes(clock) { if (online) yesterday else { failed++; null } }
      }
    }) { settle ->
      settle()
      assertEquals(yesterday, shown)
      online = false
      active.value = false
      settle()
      home.elapsed = 660_000L // their day ended a minute ago
      active.value = true
      settle()
      assertEquals("asked, without an answer", 1, failed)
      assertEquals(yesterday, shown)
    }
  }

  @Test fun sunTimesAreReadAgainWhenTheClockChanges() = inZone("America/Los_Angeles") {
    val clock = mutableStateOf(Date(ms("2026-03-08T09:58:00Z")))
    var reads = 0
    HomeComposition().run({ homeSunTimes(clock) { reads++; sunEndingIn(36_000_000L) } }) { settle ->
      settle()
      clock.value = Date(ms("2026-03-08T09:59:00Z"))
      settle()
      assertEquals(1, reads)
      clock.value = Date(ms("2026-03-08T10:00:00Z"))
      settle()
      assertEquals(2, reads)
    }
  }

  private fun inZone(id: String, test: () -> Unit) {
    val before = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone(id))
    try { test() } finally { TimeZone.setDefault(before) }
  }

  /** The cards need a screen, so only the text can tell that they hang on the clock. */
  @Test fun theCardsHangOnTheClock() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }
    val calendar = File(root, "ApprovedHomeCalendar.kt").readText()
    assertTrue("rememberByMinute(clock, current.events, use24, zoneId)" in calendar)
    assertTrue("produceHomeCalendar(HomeCalendarState(), url, zoneId," in calendar && "= rememberHomeClock()" in calendar)
    val today = File(root, "HomeTodayWidget.kt").readText()
    assertTrue("rememberByMinute(clock, calendarRead, use24, zoneId)" in today)
    assertTrue("produceHomeCalendar(TodayCalendarRead(), calendarUrl, zoneId," in today && "= rememberHomeClock()" in today)
    assertTrue("LaunchedEffect(resumes, use24, alarmLedger?.armed, refusals, day)" in today)
    assertTrue("homeSunTimes(clock)" in today && "homeDayForecast(unit)" in today)
  }

  private companion object {
    const val URL = "https://example.test/calendar.ics"
  }
}
