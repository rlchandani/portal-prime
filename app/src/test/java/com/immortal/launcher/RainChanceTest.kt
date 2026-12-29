/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.settings.BoolSpec
import com.immortal.launcher.settings.SettingsDomains
import com.immortal.launcher.settings.effectiveScope
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** "Chance of rain" on Home's Weather card: whose day it is, what it says, and when it has room. */
class RainChanceTest {
  /** Two days at UTC-8: the 22nd ends at 08:00 UTC on the 23rd. */
  private fun forecast(rain: String? = "[60,10]", days: String = "\"2026-12-22\",\"2026-12-23\""): Weather.Forecast =
      Weather.parseForecast("""
          {"utc_offset_seconds":-28800,
           "daily":{"time":[$days],"weather_code":[61,2],"temperature_2m_max":[64,60],"temperature_2m_min":[55,50]
             ${rain?.let { ",\"precipitation_probability_max\":$it" }.orEmpty()}},
           "hourly":{"time":[],"weather_code":[],"temperature_2m":[]}}""", noon)

  private val noon = Instant.parse("2026-12-22T20:00:00Z").toEpochMilli()
  private val midnight = Instant.parse("2026-12-23T08:00:00Z").toEpochMilli()

  @Test fun todaysChanceIsTheFirstDays() {
    assertEquals(60, RainChance.today(forecast(), noon))
    assertEquals("H: 64° · L: 55° · Rain 60%", RainChance.line("H: 64° · L: 55°", 60))
  }

  @Test fun noRainExpectedIsSaidButAMissingValueIsNot() {
    assertEquals(0, RainChance.today(forecast("[0,10]"), noon))
    assertNull(RainChance.today(forecast("[null,10]"), noon))
    assertNull(RainChance.today(forecast(rain = null), noon))
    assertNull(RainChance.today(null, noon))
    assertNull(RainChance.today(Weather.Forecast(emptyList(), emptyList(), midnight), noon))
  }

  @Test fun todayCountsUntilTheLocationsMidnightAndNeverAfterIt() {
    assertEquals(60, RainChance.today(forecast(), midnight - 1))
    assertNull(RainChance.today(forecast(), midnight))
  }

  @Test fun aDayThatCannotBeReadShowsNothing() {
    assertNull(RainChance.today(forecast(days = "\"?\",\"2026-12-23\""), noon))
  }

  @Test fun aKeptForecastKeepsItsChanceForThreeHoursButNotPastMidnight() {
    fun shownAfter(readAt: Long, laterMs: Long): Int? {
      val answer = forecast()
      val kept = HomeWeatherKeep.after(null, answer, nowMs = 0L, leftMs = answer.leftMs(readAt))
      val failedSince = HomeWeatherKeep.after(kept, null, nowMs = laterMs)
      return RainChance.today(failedSince?.shown(laterMs), readAt + laterMs)
    }
    assertEquals(60, shownAfter(noon, 3 * HOUR - 1))
    assertNull(shownAfter(noon, 3 * HOUR))
    assertEquals(60, shownAfter(midnight - HOUR, HOUR - 1))
    assertNull(shownAfter(midnight - HOUR, HOUR))
  }

  @Test fun aNewerForecastWithoutAChanceDropsTheOlderOne() {
    val older = HomeWeatherKeep.after(null, forecast(), nowMs = 0L)
    val newer = HomeWeatherKeep.after(older, forecast(rain = null), nowMs = HOUR)
    assertNull(RainChance.today(newer?.shown(HOUR), noon + HOUR))
  }

  @Test fun itShowsOnlyWhereTheWholeLineIsInView() {
    val room = RainChance.Room(widthPx = 396, bottomPx = 220)
    assertTrue(RainChance.fits(396, room, viewportPx = 220))
    assertFalse("too wide", RainChance.fits(397, room, viewportPx = 220))
    assertFalse("cut off below", RainChance.fits(300, room, viewportPx = 219))
    assertFalse("not measured yet", RainChance.fits(300, null, viewportPx = 220))
    assertFalse("not measured yet", RainChance.fits(300, room, viewportPx = 0))
  }

  @Test fun theSwitchIsOffExperimentalAndForThisPortalOnly() {
    val spec = SettingsDomains.immortal.specs.single { it.key == KEY } as BoolSpec<*>
    assertFalse(ImmortalSettings.Settings().weatherRainChance)
    assertEquals(FeatureRegistry.RAIN_CHANCE, spec.feature)
    assertEquals(FeatureStage.EXPERIMENTAL, FeatureRegistry.RAIN_CHANCE.stage)
    assertFalse(spec.effectiveScope.synced)
    assertEquals("w-weather", settingsControlHome("immortal.$KEY"))
  }

  @Test fun theSwitchIsSavedAndReadBack() {
    val prefs = ScreensaverTestPrefs()
    Mockito.`when`(prefs.context.getSharedPreferences(ImmortalSettings.PREFS, Context.MODE_PRIVATE)).thenReturn(prefs)
    assertFalse(ImmortalSettings.load(prefs.context).weatherRainChance)
    ImmortalSettings.setWeatherRainChance(prefs.context, true)
    assertTrue(ImmortalSettings.load(prefs.context).weatherRainChance)
    assertTrue(SettingsDomains.immortal.flatJson(prefs.context).getBoolean(KEY))
    assertEquals(setOf(KEY), SettingsDomains.immortal.applyValues(prefs.context, JSONObject().put(KEY, false)))
    assertFalse(ImmortalSettings.load(prefs.context).weatherRainChance)
  }

  private companion object {
    const val KEY = "weatherRainChance"
    const val HOUR = 3_600_000L
  }
}
