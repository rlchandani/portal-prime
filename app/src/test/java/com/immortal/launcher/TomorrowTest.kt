/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.immortal.launcher.settings.BoolSpec
import com.immortal.launcher.settings.SettingsPresentation
import com.immortal.launcher.settings.SettingsSyncCatalog
import com.immortal.launcher.settings.TomorrowCardSettings
import com.immortal.launcher.settings.effectiveScope
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The Tomorrow card: when it shows, what its sheet says, and its switch. */
class TomorrowTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val la = TimeZone.getTimeZone("America/Los_Angeles")

  /** A Wednesday evening; tomorrow is Thursday the 31st. */
  private val evening = "2026-12-30T19:00:00Z"
  private val day = TomorrowDay.of(ms(evening), utc)

  private fun ms(time: String) = ZonedDateTime.parse(time).toInstant().toEpochMilli()

  private fun event(start: String, end: String, title: String = "Event", allDay: Boolean = false, place: String? = null) =
      CalendarFeed.Event(ms(start), ms(end), title, allDay, place)

  private fun events(vararg list: CalendarFeed.Event, unavailable: Boolean = false, use24: Boolean = true) =
      Tomorrow.events(CalendarFeed.Result(list.toList(), unavailable), day, use24, utc, Locale.US)

  private fun times(vararg list: CalendarFeed.Event) = events(*list).entries.map { it.title to it.time }

  // --- when ---

  @Test fun theCardShowsFromSixUntilElevenInTheEvening() {
    fun at(time: String) = Tomorrow.cardVisible(ms("2026-12-30T${time}:00Z"), utc, null)
    assertEquals(listOf(false, true, true, false), listOf("17:59", "18:00", "22:59", "23:00").map(::at))
    assertFalse("not in the morning", at("08:00"))
  }

  @Test fun hiddenThisEveningItIsBackTheNext() {
    val today = BriefingPolicy.localDay(ms(evening), utc)
    assertFalse(Tomorrow.cardVisible(ms(evening), utc, today))
    assertTrue(Tomorrow.cardVisible(ms("2026-12-31T19:00:00Z"), utc, today))
  }

  @Test fun offGuestsAndAPersonalOrFamilyHomeCloseCardAndSheet() {
    fun home(view: WhosThereView, kids: Boolean = false) =
        WhosThereHomeView.of(view, emptyList(), guests = false, kids = kids, learning = false)
    val shared = home(WhosThereView.Shared)
    assertTrue(Tomorrow.allowed(true, shared, guests = false))
    assertTrue("Kids mode: like Good morning", Tomorrow.allowed(true, home(WhosThereView.Shared, kids = true), guests = false))
    assertFalse(Tomorrow.allowed(false, shared, guests = false))
    assertFalse(Tomorrow.allowed(true, shared, guests = true))
    assertFalse(Tomorrow.allowed(true, home(WhosThereView.Personal("a", othersNear = false)), guests = false))
    assertFalse(Tomorrow.allowed(true, home(WhosThereView.Family(listOf("a", "b"))), guests = false))
  }

  @Test fun tomorrowIsALocalDateAlsoWhenTheClockChanges() {
    fun hours(day: TomorrowDay) = (day.endMs - day.startMs) / HOUR
    val autumn = TomorrowDay.of(ms("2026-10-31T19:00:00-07:00"), la)
    assertEquals(ms("2026-11-01T00:00:00-07:00") to 25L, autumn.startMs to hours(autumn))
    val spring = TomorrowDay.of(ms("2026-03-07T19:00:00-08:00"), la)
    assertEquals(ms("2026-03-08T00:00:00-08:00") to 23L, spring.startMs to hours(spring))
    assertEquals("the same all evening", day, TomorrowDay.of(ms("2026-12-30T23:59:59Z"), utc))
    assertFalse("another one from midnight, which closes the sheet", day == TomorrowDay.of(ms("2026-12-31T00:00:00Z"), utc))
  }

  // --- events ---

  @Test fun onlyTomorrowsEventsAreListedAllDayFirst() {
    assertEquals(listOf("Holiday" to "All-day", "Dentist" to "09:00 – 10:00"), times(
        event("2026-12-30T20:00:00Z", "2026-12-30T21:00:00Z", "Tonight"),
        event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z", "Dentist"),
        event("2026-12-31T00:00:00Z", "2027-01-01T00:00:00Z", "Holiday", allDay = true),
        event("2026-12-30T00:00:00Z", "2026-12-31T00:00:00Z", "All of today", allDay = true),
        event("2027-01-01T00:00:00Z", "2027-01-01T01:00:00Z", "The day after")))
  }

  @Test fun eventsOverMidnightAreListedOnBothSides() {
    assertEquals(listOf("Party" to "Until 01:00"), times(event("2026-12-30T22:00:00Z", "2026-12-31T01:00:00Z", "Party")))
    assertEquals(listOf("Fireworks" to "23:00 – 01:00 Fri"),
        times(event("2026-12-31T23:00:00Z", "2027-01-01T01:00:00Z", "Fireworks")))
    assertEquals("over at midnight", emptyList<Pair<String, String>>(),
        times(event("2026-12-30T22:00:00Z", "2026-12-31T00:00:00Z")))
    assertEquals(listOf("Trip" to "All-day · until Sat"),
        times(event("2026-12-29T00:00:00Z", "2027-01-03T00:00:00Z", "Trip", allDay = true)))
  }

  @Test fun aPrivateEventKeepsOnlyItsTime() {
    val secret = event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z", "Surprise #private", place = "Town hall")
    assertEquals(listOf(CalendarWeek.Entry("Private", "09:00 – 10:00", null, "Private, 09:00 to 10:00")), events(secret).entries)
  }

  @Test fun theCalendarSaysWhyItIsEmpty() {
    val tonight = event("2026-12-30T20:00:00Z", "2026-12-30T21:00:00Z")
    val dentist = event("2026-12-31T09:00:00Z", "2026-12-31T10:00:00Z")
    assertEquals("Nothing on the calendar", events(tonight).note)
    assertNull(events(dentist).note)
    assertEquals("Calendar unavailable", events(unavailable = true).note)
    assertTrue(events(dentist, unavailable = true).let { it.entries.size == 1 && "saved" in it.note.orEmpty() })
    assertTrue("No calendar added" in Tomorrow.events(null, day, true, utc).note.orEmpty())
  }

  // --- weather ---

  private fun forecast(endsAt: Long?) = Weather.Forecast((0..6).map {
    Weather.DayForecast("Day $it", 61, 10 + it, it, rainChance = if (it == 1) 40 else null)
  }, emptyList(), endsAt)

  @Test fun theForecastsSecondDayIsTomorrowWhileItsFirstIsToday() {
    val shown = Tomorrow.weather(forecast(ms("2026-12-31T00:00:00Z")), day)
    assertEquals(Tomorrow.DayWeather(Weather.emoji(61), "High 11° · Low 1°", "40% chance of rain",
        "Rain, high 11°, low 1°, 40% chance of rain"), shown)
  }

  @Test fun aForecastWithoutTodayOrTomorrowNeverShowsAnotherDay() {
    val whole = forecast(ms("2026-12-31T00:00:00Z")).let { f -> f.copy(days = f.days.mapIndexed { i, d -> d.copy(ahead = i) }) }
    assertEquals("High 11° · Low 1°", Tomorrow.weather(whole.copy(days = whole.days.drop(1)), day)?.range)
    assertNull(Tomorrow.weather(whole.copy(days = whole.days.filterIndexed { i, _ -> i != 1 }), day))
  }

  @Test fun aForecastFromYesterdayOrAnotherZoneStillGivesTheRightDate() {
    assertEquals("High 12° · Low 2°", Tomorrow.weather(forecast(ms("2026-12-30T00:00:00Z")), day)?.range)
    assertEquals("already the 31st at the location", "High 10° · Low 0°",
        Tomorrow.weather(forecast(ms("2027-01-01T00:00:00+09:00")), day)?.range)
  }

  @Test fun withoutAForecastForTomorrowThereIsNoWeather() {
    assertNull(Tomorrow.weather(null, day))
    assertNull("its days can't be placed", Tomorrow.weather(forecast(null), day))
    assertNull("too old", Tomorrow.weather(forecast(ms("2026-12-20T00:00:00Z")), day))
    assertNull(Tomorrow.weather(forecast(ms("2026-12-31T00:00:00Z")).copy(days = emptyList()), day))
  }

  @Test fun theClockChangeNightHasItsWeather() {
    val autumn = TomorrowDay.of(ms("2026-10-31T19:00:00-07:00"), la)
    assertEquals("High 11° · Low 1°", Tomorrow.weather(forecast(ms("2026-11-01T00:00:00-07:00")), autumn)?.range)
  }

  // --- alarm ---

  private val everyDay = (Calendar.SUNDAY..Calendar.SATURDAY).toSet()

  private fun alarm(hour: Int, days: Set<Int> = everyDay, enabled: Boolean = true, label: String = "") = MoreAlarms.Alarm(1,
      AlarmConfig.Config(enabled = enabled, hour = hour, minute = 0, days = days, label = label))

  private fun plain(vararg alarms: MoreAlarms.Alarm) = alarms.map { AlarmSkip.plain(it, ms(evening), utc) }

  private fun first(upcoming: List<AlarmSkip.Upcoming>) = Tomorrow.firstAlarm(upcoming, day, utc)?.second

  @Test fun theEarliestAlarmOfTomorrowIsTheFirst() {
    assertEquals(ms("2026-12-31T06:00:00Z"), first(plain(alarm(7), alarm(6), alarm(5, enabled = false))))
    assertNull(first(emptyList()))
    assertNull("Friday's is not tomorrow's", first(plain(alarm(7, days = setOf(Calendar.FRIDAY)))))
  }

  @Test fun anAlarmLaterTonightCountsWithTomorrowsRingOnly() {
    assertEquals(ms("2026-12-31T22:00:00Z"), first(plain(alarm(22))))
    assertNull("once, tonight", first(plain(alarm(22, days = emptySet()))))
    assertEquals("once, tomorrow", ms("2026-12-31T07:00:00Z"), first(plain(alarm(7, days = emptySet()))))
  }

  @Test fun anAlarmAtMidnightBelongsToTheDayItBegins() {
    assertEquals(day.startMs, first(plain(alarm(0))))
    assertNull("the midnight that ends tomorrow", first(plain(alarm(0, days = setOf(Calendar.FRIDAY)))))
  }

  @Test fun alarmsOnAClockChangeNightKeepTheirTime() {
    fun ring(evening: String, hour: Int, zone: TimeZone): Long? =
        Tomorrow.firstAlarm(listOf(AlarmSkip.plain(alarm(hour), ms(evening), zone)), TomorrowDay.of(ms(evening), zone), zone)?.second
    val autumn = "2026-10-31T19:00:00-07:00"
    assertEquals(ms("2026-11-01T07:00:00-08:00"), ring(autumn, 7, la))
    assertEquals("also after one tonight", ms("2026-11-01T23:00:00-08:00"), ring(autumn, 23, la))
    val spring = "2026-03-07T19:00:00-08:00"
    assertEquals(ms("2026-03-08T07:00:00-07:00"), ring(spring, 7, la))
    assertEquals("2 AM is skipped that night", ms("2026-03-08T03:00:00-07:00"), ring(spring, 2, la))
    assertEquals("a day that begins at 1 AM", ms("2026-09-06T01:00:00-03:00"),
        ring("2026-09-05T19:00:00-04:00", 0, TimeZone.getTimeZone("America/Santiago")))
  }

  @Test fun aSkippedRingIsNotTheFirstAlarm() {
    val now = AlarmLedger.Moment(wallMs = ms(evening), elapsedMs = HOUR, boot = 1)
    val seven = alarm(7)
    val skip = AlarmSkip.of(seven.id, seven.config, ms("2026-12-31T07:00:00Z"), now)
    val skipped = AlarmSkip.upcoming(seven, skip, now, utc)
    assertNull(first(listOf(skipped)))
    assertEquals(ms("2026-12-31T09:00:00Z"), first(listOf(skipped) + plain(alarm(9))))
  }

  @Test fun theAlarmLineFollowsTheClockSetting() {
    val at = alarm(7, label = "School").config to ms("2026-12-31T07:00:00Z")
    assertEquals("07:00 · School", Tomorrow.alarmLine(at, true, utc, Locale.US))
    assertEquals("7:00 AM · School", Tomorrow.alarmLine(at, false, utc, Locale.US))
    assertEquals("No alarm tomorrow", Tomorrow.alarmLine(null, true, utc, Locale.US))
  }

  // --- the switch ---

  @Test fun itIsOffUntilSomebodyTurnsItOnAndRemembersTheHiddenEvening() {
    val context = PrefsPortal().context
    assertFalse(TomorrowCardConfig.load(context).enabled)
    assertNull(TomorrowCardConfig.hiddenDay(context))
    assertEquals(setOf("enabled"), TomorrowCardSettings.domain.apply(context, JSONObject().put("enabled", true)))
    assertTrue(TomorrowCardConfig.load(context).enabled)
    TomorrowCardConfig.hideFor(context, 20_000L)
    assertEquals(20_000L, TomorrowCardConfig.hiddenDay(context))
  }

  @Test fun theSwitchIsExperimentalOnThisPortalOnlyAndExplainsItself() {
    val spec = TomorrowCardSettings.domain.specs.single() as BoolSpec<*>
    assertSame(FeatureRegistry.TOMORROW_CARD, spec.feature)
    assertEquals(FeatureStage.EXPERIMENTAL, FeatureRegistry.TOMORROW_CARD.stage)
    assertFalse(spec.effectiveScope.synced)
    assertTrue("tomorrowcard.enabled" in SettingsSyncCatalog.NEVER_SYNC)
    assertEquals(SettingsPageIds.HOME, settingsControlHome("tomorrowcard.enabled"))
    assertEquals(spec.help, SettingsPresentation.conciseHelp("tomorrowcard", spec.key, spec.help))
    assertTrue("Home reads it in its first frame", TomorrowCardConfig.PREFS in StartupPrefsWarmup.FILES)
  }

  // --- composed ---

  /** On, the card needs Android's lifecycle at once, which isn't there: off, nothing past the switch may be composed. */
  @Test fun offComposesNothingBehindTheSwitch() {
    val context = PrefsPortal().context
    fun compose() = HomeComposition().run({
      CompositionLocalProvider(LocalContext provides context) { TomorrowHomeCard() }
    }) { settle -> settle() }
    compose()
    TomorrowCardConfig.setEnabled(context, true)
    assertTrue("on, it goes further", runCatching { compose() }.isFailure)
  }

  private var allowed by mutableStateOf(true)
  private var inFront by mutableStateOf(true)
  private var now by mutableStateOf(0L)
  private var tap: (() -> Unit)? = null
  private var sheet: TomorrowDay? = null

  /** The real rules for card and sheet with stand-ins for what they draw: [tap] is set while the card is there. */
  private fun place(test: suspend (suspend () -> Unit) -> Unit) {
    now = ms(evening)
    HomeComposition().run({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides inFront) {
        TomorrowPlace(allowed, now, utc, null,
            card = { open -> DisposableEffect(open) { tap = open; onDispose { tap = null } } },
            sheet = { day, _ -> DisposableEffect(day) { sheet = day; onDispose { sheet = null } } })
      }
    }, test)
  }

  @Test fun theSheetOpensOnlyByATap() = place { settle ->
    settle()
    assertNull(sheet)
    tap!!()
    settle()
    assertEquals(day, sheet)
  }

  @Test fun anotherTabOrGuestsCloseTheSheetForGood() = place { settle ->
    listOf<(Boolean) -> Unit>({ inFront = it }, { allowed = it }).forEach { there ->
      settle()
      tap!!()
      settle()
      assertEquals(day, sheet)
      there(false)
      settle()
      assertNull(sheet)
      there(true)
      settle()
      assertNull("back, but closed", sheet)
    }
  }

  @Test fun anOpenSheetOutlivesTheCardButNotTheDay() = place { settle ->
    settle()
    tap!!()
    settle()
    now = ms("2026-12-30T23:30:00Z")
    settle()
    assertNull(tap)
    assertEquals(day, sheet)
    now = ms("2026-12-31T00:00:00Z")
    settle()
    assertNull(sheet)
  }

  @Test fun anOpenSheetFollowsAChangedAlarmAResumeAndThePause() {
    var armed by mutableStateOf("07:00")
    var resumes by mutableStateOf(0)
    val pauses = Channel<Unit>(Channel.UNLIMITED)
    val dentist = Tomorrow.Events(listOf(CalendarWeek.Entry("Dentist", "09:00", null, "Dentist, 09:00")))
    val failed = Tomorrow.Events(emptyList(), note = "Calendar unavailable", failed = true)
    val rain = Tomorrow.DayWeather("", "High 11° · Low 1°", null, "Rain")
    var events = failed
    var weather: Tomorrow.DayWeather? = null
    var eventReads = 0
    var facts = TomorrowFacts()
    val reads = TomorrowReads({ eventReads++; events }, { weather?.let(::TomorrowForecast) }, { armed }, { pauses.receive() })
    HomeComposition().run({ facts = rememberTomorrowFacts(day, resumes, armed, reads) }) { settle ->
      settle()
      assertEquals(TomorrowFacts(failed, TomorrowForecast(null), "07:00"), facts)
      assertEquals("a failure is not tried again at once", 1, eventReads)

      armed = "08:00"
      settle()
      assertEquals("08:00", facts.alarm)
      assertEquals("only the alarm", 1, eventReads)

      events = dentist
      weather = rain
      repeat(3) { pauses.send(Unit) }
      settle()
      assertEquals("tried again after the pause", TomorrowFacts(dentist, TomorrowForecast(rain), "08:00"), facts)
      assertEquals(2, eventReads)

      events = failed
      weather = null
      resumes++
      settle()
      assertEquals(3, eventReads)
      assertEquals("what was there stays", dentist.entries to rain, facts.events?.entries to facts.weather?.day)
      assertTrue("saved" in facts.events?.note.orEmpty())
    }
  }

  @Test fun afterAFailureTheCalendarAndTheWeatherComeBackWithTheNetwork() {
    val dentist = Tomorrow.Events(listOf(CalendarWeek.Entry("Dentist", "09:00", null, "Dentist, 09:00")))
    val rain = Tomorrow.DayWeather("", "High 11° · Low 1°", null, "Rain")
    var online = false
    val asked = mutableListOf<String>()
    val waits = mutableListOf<Long>()
    var facts = TomorrowFacts()
    val reads = TomorrowReads(
        { asked += "events"; if (online) dentist else Tomorrow.Events(emptyList(), note = "Calendar unavailable", failed = true) },
        { asked += "weather"; if (online) TomorrowForecast(rain) else null },
        { asked += "alarm"; "07:00" },
        { waits += it; awaitCancellation() })
    HomeComposition().run({ facts = rememberTomorrowFacts(day, 0, null, reads) }) { settle ->
      settle()
      assertEquals(listOf("alarm", "events", "weather"), asked.sorted())
      assertEquals("the two failures wait a minute", listOf(60_000L, 60_000L, 600_000L), waits.sorted())

      online = true
      NetworkReturns.note()
      settle()
      assertEquals(TomorrowFacts(dentist, TomorrowForecast(rain), "07:00"), facts)
      assertEquals("the alarm needs no network", listOf("alarm", "events", "events", "weather", "weather"), asked.sorted())
      assertEquals("after a good answer it is calm again", listOf(600_000L, 600_000L), waits.takeLast(2))

      NetworkReturns.note()
      settle()
      assertEquals("nothing is downloaded twice", 5, asked.size)
    }
  }

  @Test fun aForecastWithoutTomorrowIsAnAnswerAndIsNotAskedForAgainSoon() {
    val waits = mutableListOf<Long>()
    var asked = 0
    var facts = TomorrowFacts()
    val reads = TomorrowReads({ Tomorrow.Events(emptyList()) },
        { asked++; TomorrowLoader.forecast(forecast(ms("2026-12-20T00:00:00Z")), day) }, { "07:00" }, { waits += it; awaitCancellation() })
    HomeComposition().run({ facts = rememberTomorrowFacts(day, 0, null, reads) }) { settle ->
      settle()
      assertEquals(TomorrowForecast(null), facts.weather)
      assertEquals(listOf(600_000L, 600_000L, 600_000L), waits)
      NetworkReturns.note()
      settle()
      assertEquals(1, asked)
    }
    assertNull("one that couldn't be read is a failure", TomorrowLoader.forecast(null, day))
  }

  // --- failures ---

  @Test fun aSourceThatCannotBeReadSaysSoAndKeepsTheReasonOutOfTheLog() {
    val broken = Mockito.mock(Context::class.java)
    Mockito.`when`(broken.applicationContext).thenReturn(broken)
    Mockito.`when`(broken.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
        .thenThrow(IllegalStateException("https://example.com/secret.ics"))
    Mockito.mockStatic(Log::class.java).use { log ->
      assertEquals(Tomorrow.Events(emptyList(), note = "Calendar unavailable", failed = true),
          TomorrowLoader.events(broken, day, utc))
      assertNull(TomorrowLoader.weather(broken, day))
      assertEquals("never \"No alarm\" when that isn't known", "Alarms can’t be read right now",
          TomorrowLoader.alarm(broken, day, utc))
      log.verify { Log.w("ImmortalTomorrow", "calendar unavailable: IllegalStateException") }
      log.verify { Log.w("ImmortalTomorrow", "alarms unavailable: IllegalStateException") }
    }
  }

  private companion object {
    const val HOUR = 3_600_000L
  }
}
