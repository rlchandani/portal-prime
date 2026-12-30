/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.settings.BoolSpec
import com.immortal.launcher.settings.SettingsPresentation
import com.immortal.launcher.settings.SettingsSyncCatalog
import com.immortal.launcher.settings.TomorrowCardSettings
import com.immortal.launcher.settings.effectiveScope
import java.io.File
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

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

  /** Composition can't run here: off draws nothing, and only the open sheet reads the calendar and the forecast. */
  @Test fun offDrawsNothingAndNothingIsReadBeforeTheSheetIsOpen() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }
    val card = File(root, "TomorrowHomeCard.kt").readText().substringAfter("fun TomorrowHomeCard(").substringBefore("\n}\n")
    assertTrue(card.indexOf("if (!enabled) return") in 0 until card.indexOf("HomeGreetingCard("))
    assertFalse("TomorrowLoader" in card)
    assertTrue("if (open) TomorrowSheet(" in card)
  }

  private companion object {
    const val HOUR = 3_600_000L
  }
}
