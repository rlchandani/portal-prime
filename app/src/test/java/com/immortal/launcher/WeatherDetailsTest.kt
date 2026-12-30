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
import com.immortal.launcher.settings.WeatherFullSettings
import com.immortal.launcher.settings.effectiveScope
import java.io.File
import java.time.Instant
import java.util.Locale
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** "Weather in full": the rows of the sheet behind Home's Weather card, and its switch. */
class WeatherDetailsTest {
  private val savedLocale: Locale = Locale.getDefault()

  @Before fun pinLocale() = Locale.setDefault(Locale.US)

  @After fun restoreLocale() = Locale.setDefault(savedLocale)

  /** Tuesday the 22nd, 12:30 at UTC-8; its day ends at 08:00 UTC on the 23rd. */
  private val noon = Instant.parse("2026-12-22T20:30:00Z").toEpochMilli()
  private val midnight = Instant.parse("2026-12-23T08:00:00Z").toEpochMilli()

  private fun forecast(
      rain: String? = "[60,10,0,null,35,100,5]",
      highs: String = "[64,60,58,57,59,61,62]",
      lows: String = "[55,50,49,48,47,51,52]",
      now: Long = noon,
  ): Weather.Forecast {
    val days = (22..28).joinToString(",") { "\"2026-12-$it\"" }
    val stamps = (22..23).flatMap { day -> (0..23).map { "\"2026-12-%d".format(day) + "T%02d:00\"".format(it) } }
    return Weather.parseForecast("""
        {"utc_offset_seconds":-28800,
         "daily":{"time":[$days],"weather_code":[61,2,0,3,80,95,1],"temperature_2m_max":$highs,"temperature_2m_min":$lows
           ${rain?.let { ",\"precipitation_probability_max\":$it" }.orEmpty()}},
         "hourly":{"time":[${stamps.joinToString(",")}],"weather_code":[${stamps.joinToString(",") { "2" }}],
           "temperature_2m":[${stamps.indices.joinToString(",")}]}}""", now)
  }

  // --- the days ---

  @Test fun allSevenDaysAreListedFromToday() {
    val days = WeatherDetails.days(forecast(), noon)
    assertEquals(listOf("Today", "Wed", "Thu", "Fri", "Sat", "Sun", "Mon"), days.map { it.label })
    assertEquals("64°" to "55°", days.first().high to days.first().low)
    assertEquals("62°" to "52°", days.last().high to days.last().low)
  }

  @Test fun eachDayHasItsOwnChanceOfRainAndAMissingOneSaysNothing() {
    assertEquals(listOf("Rain 60%", "Rain 10%", "Rain 0%", null, "Rain 35%", "Rain 100%", "Rain 5%"),
        WeatherDetails.days(forecast(), noon).map { it.rain })
    val without = WeatherDetails.days(forecast(rain = null), noon)
    assertEquals(7, without.size)
    assertTrue(without.all { it.rain == null })
  }

  @Test fun bothUnitsShowTheForecastsOwnNumbers() {
    val celsius = forecast(highs = "[18,16,14,14,15,-1,0]", lows = "[13,10,9,9,8,-11,-12]")
    val days = WeatherDetails.days(celsius, noon)
    assertEquals("18°" to "13°", days[0].high to days[0].low)
    assertEquals("-1°" to "-11°", days[5].high to days[5].low)
    assertEquals("64°", WeatherDetails.days(forecast(), noon).first().high)
  }

  @Test fun yesterdayIsNeverCalledToday() {
    assertEquals(7, WeatherDetails.days(forecast(), midnight - 1).size)
    assertEquals(emptyList<WeatherDetails.Day>(), WeatherDetails.days(forecast(), midnight))
  }

  @Test fun aRowIsReadOutAsOneSentence() {
    val days = WeatherDetails.days(forecast(), noon)
    assertEquals("Today, Rain, high 64°, low 55°, chance of rain 60%", days[0].spoken)
    assertEquals("Fri, Cloudy, high 57°, low 48°", days[3].spoken)
  }

  // --- the hours ---

  @Test fun twelveHoursAreListedFromNow() {
    val hours = WeatherDetails.hours(forecast(), use24Hour = false)
    assertEquals(12, hours.size)
    assertEquals(listOf("Now", "1 PM", "2 PM"), hours.take(3).map { it.label })
    assertEquals("11 PM", hours.last().label)
    assertEquals("12°", hours.first().temp)
    assertEquals("Now, Partly cloudy, 12°", hours.first().spoken)
  }

  @Test fun theHoursFollowTheClockSettingAndPassMidnight() {
    val late = forecast(now = midnight - 3 * HOUR)
    assertEquals(listOf("Now", "22", "23", "00"), WeatherDetails.hours(late, use24Hour = true).take(4).map { it.label })
    assertEquals(listOf("Now", "10 PM", "11 PM", "12 AM"), WeatherDetails.hours(late, use24Hour = false).take(4).map { it.label })
  }

  @Test fun hoursThatPassedSinceTheDownloadAreGone() {
    val later = forecast().startingAt(noon + 2 * HOUR)
    val hours = WeatherDetails.hours(later, use24Hour = false)
    assertEquals(10, hours.size)
    assertEquals(listOf("Now", "3 PM"), hours.take(2).map { it.label })
  }

  // --- the sheet ---

  @Test fun withoutAForecastThereAreNoRows() {
    assertTrue(WeatherDetails.days(null, noon).isEmpty())
    assertTrue(WeatherDetails.hours(null, use24Hour = false).isEmpty())
  }

  @Test fun theTitleNamesThePlaceWhenItIsKnown() {
    assertEquals("Weather in Boston", WeatherDetails.title("Boston"))
    assertEquals("Weather", WeatherDetails.title(" "))
    assertEquals("Weather", WeatherDetails.title(null))
  }

  @Test fun theSheetUsesTheCardsForecastAndSurvivesLosingIt() {
    val sheet = source("WeatherDetails.kt")
    assertFalse("no request of its own", "fetch" in sheet)
    assertFalse("the forecast can go while the sheet closes", "!!" in sheet || ".first()" in sheet)
    assertEquals("a tap opens it with the card's own forecast", 1, cardLines().count {
      it == "if (full && showFull) WeatherDetailsSheet(current?.city, forecast, quarter, use24Hour) { showFull = false }"
    })
    assertEquals("only the tap opens it", 1, cardLines().count { "showFull = true" in it })
  }

  @Test fun switchingOffClosesTheSheetForGood() =
      assertEquals(1, cardLines().count { it == "LaunchedEffect(full) { if (!full) showFull = false }" })

  /** One stop per day and per row of hours: a remote has nothing else to move to below Close. */
  @Test fun aRemoteCanStepThroughTheWholeSheet() {
    val sheet = source("WeatherDetails.kt")
    for (row in listOf("WeatherDayRow", "WeatherHoursRow")) {
      val body = sheet.substringAfter("private fun $row(").substringBefore("\n}\n")
      assertTrue(row, "Modifier.fillMaxWidth().remoteStop()" in body)
    }
  }

  /** Off, the card has no click of its own; on, holding it still opens Customize. */
  @Test fun onlyTheSwitchMakesTheCardAButtonAndHoldingItStillCustomizes() {
    val card = cardLines()
    assertTrue("never in Customize", "val opens = full && !LocalWidgetEditing.current" in card)
    assertTrue(card.any { "if (!opens) Modifier else Modifier.tvFocusable(" in it })
    assertTrue(card.any { "onLongClick = onEnterEdit, onLongClickLabel = \"Customize Home\") { showFull = true }" in it })
    assertTrue("KIND_WEATHER -> ApprovedHomeWeather(modifier, onEnterEdit)" in source("HomeWidgetContent.kt"))
  }

  // --- the switch ---

  @Test fun itIsOffUntilSomebodyTurnsItOn() {
    val context = PrefsPortal().context
    assertFalse(WeatherFullConfig.load(context).enabled)
    assertEquals(setOf("enabled"), WeatherFullSettings.domain.apply(context, JSONObject().put("enabled", true)))
    assertTrue(WeatherFullConfig.load(context).enabled)
  }

  @Test fun theSwitchIsExperimentalOnThisPortalOnlyAndExplainsItself() {
    val spec = WeatherFullSettings.domain.specs.single() as BoolSpec<*>
    assertSame(FeatureRegistry.WEATHER_FULL, spec.feature)
    assertEquals(FeatureStage.EXPERIMENTAL, FeatureRegistry.WEATHER_FULL.stage)
    assertNull(FeatureRegistry.WEATHER_FULL.evidenceVersion)
    assertFalse(spec.effectiveScope.synced)
    assertTrue("weatherfull.enabled" in SettingsSyncCatalog.NEVER_SYNC)
    assertEquals(SettingsPageIds.WEATHER, settingsControlHome("weatherfull.enabled"))
    assertEquals(spec.help, SettingsPresentation.conciseHelp("weatherfull", spec.key, spec.help))
    assertTrue("Home reads it in its first frame", WeatherFullConfig.PREFS in StartupPrefsWarmup.FILES)
  }

  /** The card's code, trimmed, without comment lines, so code that is commented out counts as removed. */
  private fun cardLines(): List<String> =
      source("ApprovedHomeWeather.kt").lines().map { it.trim() }.filterNot { it.startsWith("//") }

  private fun source(name: String): String =
      File(listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
          .first { it.exists() }, name).readText()

  private companion object {
    const val HOUR = 3_600_000L
  }
}
