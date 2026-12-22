/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.immortal.launcher.settings.SettingsSyncCatalog
import com.immortal.launcher.settings.WeatherSettings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The chosen weather location: what is saved, who uses it, and the city search. */
class WeatherPlaceTest {
  private val boston = WeatherPlace("Boston, Massachusetts, United States", 42.35843, -71.05977)

  private fun prefs(vararg saved: Pair<String, Any?>) = ScreensaverTestPrefs(mapOf(*saved)).also {
    val name = "immortal_weather"
    Mockito.`when`(it.context.getSharedPreferences(name, Context.MODE_PRIVATE)).thenReturn(it)
  }

  // --- the saved value ---

  @Test fun aPlaceKeepsItsNameAndCoordinatesTogether() {
    assertEquals(boston, WeatherPlace.parse(boston.encode()))
    assertEquals("Boston", boston.city)
    assertEquals("Massachusetts, United States", boston.region)
    assertEquals("", WeatherPlace("Singapore", 1.29, 103.85).region)
  }

  @Test fun anythingThatIsNotARealPlaceIsRefused() {
    listOf("", "Boston", "42.3,-71.0", "42.3,-71.0,", "42.3,-71.0, ,x", "91,0,North", "0,181,East", "NaN,0,Nowhere",
        "Infinity,0,Far", "42.3,-71.0,Bos\nton", "1,2," + "x".repeat(WeatherPlace.MAX_NAME + 1)).forEach {
      assertNull(it, WeatherPlace.parse(it))
    }
  }

  // --- the resolved place ---

  @Test fun theChosenPlaceWinsOverTheDetectedOne() {
    val p = prefs("lat" to "47.8", "lon" to "-122.3", "city" to "Edmonds", "resolved_at" to System.currentTimeMillis())
    assertEquals(47.8 to -122.3, Weather.coordinates(p.context))
    WeatherPlaceConfig.setLocation(p.context, boston.encode())
    assertEquals(boston.lat to boston.lon, Weather.coordinates(p.context))
  }

  @Test fun automaticIsTheDefaultAndADamagedValueFallsBackToIt() {
    assertEquals("", WeatherPlaceConfig.load(prefs().context).location)
    val p = prefs("chosen_place" to "garbage", "lat" to "47.8", "lon" to "-122.3",
        "resolved_at" to System.currentTimeMillis())
    assertEquals(47.8 to -122.3, Weather.coordinates(p.context))
  }

  @Test fun goingBackToAutomaticLooksUpAgainButKeepsTheOfflineFallback() {
    val p = prefs("lat" to "47.8", "lon" to "-122.3", "city" to "Edmonds", "resolved_at" to 5L)
    ToolsDiscoveryCache.passes = emptyList()
    val before = Weather.placeRevision
    Weather.onPlaceChanged(p.context)
    assertEquals(0L, p.getLong("resolved_at", 0L))
    assertEquals("47.8", p.getString("lat", null))
    assertNotEquals(before, Weather.placeRevision)
    assertNull(ToolsDiscoveryCache.passes)
  }

  @Test fun choosingAPlaceLeavesTheDetectedAnswerAlone() {
    val p = prefs("chosen_place" to boston.encode(), "resolved_at" to 5L)
    Weather.onPlaceChanged(p.context)
    assertEquals(5L, p.getLong("resolved_at", 0L))
  }

  @Test fun framesAlreadyShowingHearAboutANewPlaceUntilTheyStop() {
    var heard = 0
    val stop = Weather.observePlace { heard++ }
    val p = prefs()
    Mockito.`when`(p.context.getSharedPreferences("immortal_chime", Context.MODE_PRIVATE)).thenReturn(p)
    Mockito.`when`(p.context.getSystemService(AlarmManager::class.java)).thenReturn(Mockito.mock(AlarmManager::class.java))
    try {
      Mockito.mockStatic(PendingIntent::class.java).use {
        Mockito.mockConstruction(Intent::class.java, Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)).use {
          // The household sync's own write path.
          SettingsSyncCatalog.household.apply(p.context, mapOf("weather.location" to boston.encode()))
        }
      }
      assertEquals(1, heard)
      assertEquals(boston, WeatherPlaceConfig.chosen(p.context))
    } finally { stop() }
    Weather.onPlaceChanged(prefs().context)
    assertEquals(1, heard)
  }

  @Test fun theWidgetPreviewForgetsTheOldCity() {
    HomeWidgetSnapshots.publishWeather(Weather.Current("Edmonds", 48, 2), null)
    Weather.onPlaceChanged(prefs().context)
    assertNull(HomeWidgetSnapshots.weather.value)
  }

  // --- the setting ---

  @Test fun theSettingAcceptsOnlyAutomaticOrARealPlace() {
    val p = prefs()
    fun apply(v: String) = WeatherSettings.domain.applyValues(p.context, JSONObject().put(WeatherSettings.LOCATION, v))
    assertEquals(setOf("location"), apply(boston.encode()))
    assertEquals(boston, WeatherPlaceConfig.chosen(p.context))
    assertTrue(apply("Boston").isEmpty())
    assertEquals(boston, WeatherPlaceConfig.chosen(p.context))
    assertEquals(setOf("location"), apply(""))
    assertNull(WeatherPlaceConfig.chosen(p.context))
  }

  @Test fun theHouseholdSharesOnePlace() {
    val catalog = SettingsSyncCatalog.household
    assertEquals(boston.encode(), catalog.validate("weather.location", boston.encode()))
    assertEquals("", catalog.validate("weather.location", ""))
    assertNull(catalog.validate("weather.location", "91,0,North"))
    assertEquals("", catalog.defaults()["weather.location"])
  }

  @Test fun settingsSearchFindsItOnTheWeatherPage() {
    assertEquals(SettingsPageIds.WEATHER, settingsControlHome("weather.location"))
  }

  // --- the search ---

  private val answer = """{"results":[
      {"name":"Portland","latitude":45.52345,"longitude":-122.67621,"admin1":"Oregon","country":"United States"},
      {"name":"Portland","latitude":43.65737,"longitude":-70.2589,"admin1":"Maine","country":"United States"},
      {"name":"Tokyo","latitude":35.6895,"longitude":139.69171,"admin1":"Tokyo","country":"Japan"},
      {"name":"","latitude":1.0,"longitude":1.0},{"name":"No coordinates"}]}"""

  @Test fun theSearchReadsNamesRegionsAndCoordinates() {
    val places = WeatherPlaceSearch.parse(answer)
    assertEquals(listOf("Portland, Oregon, United States", "Portland, Maine, United States", "Tokyo, Japan"),
        places.map { it.name })
    assertEquals(45.52345, places[0].lat, 1e-9)
    assertEquals(-122.67621, places[0].lon, 1e-9)
  }

  @Test fun aStateAfterTheCityStillFindsIt() {
    val asked = mutableListOf<String>()
    val result = WeatherPlaceSearch.search(" Portland, maine ", "en") { url ->
      asked += url
      if ("name=Portland&" in url) answer else """{"generationtime_ms":0.5}"""
    }
    assertEquals(2, asked.size)
    assertEquals("Portland, Maine, United States", (result as PlaceSearchResult.Found).places.first().name)
  }

  @Test fun theQueryIsEscaped() {
    val url = WeatherPlaceSearch.url("São Paulo&count=99", "pt")
    assertTrue(url, "name=S%C3%A3o+Paulo%26count%3D99&count=8&language=pt" in url)
  }

  @Test fun noMatchesAndNoConnectionAreDifferentAnswers() {
    assertEquals(PlaceSearchResult.NoMatches, WeatherPlaceSearch.search("Xqzt", "en") { """{"generationtime_ms":1}""" })
    assertEquals(PlaceSearchResult.Unavailable, WeatherPlaceSearch.search("Boston", "en") { null })
    assertEquals(PlaceSearchResult.Unavailable, WeatherPlaceSearch.search("Boston", "en") { "<html>sign in</html>" })
    val none = PlaceSearchState.Done("Xqzt", PlaceSearchResult.NoMatches).message.orEmpty()
    val offline = PlaceSearchState.Done("Boston", PlaceSearchResult.Unavailable).message.orEmpty()
    assertTrue(none, "Xqzt" in none)
    assertTrue(offline, "internet" in offline)
  }

  @Test fun oneLetterIsNotSearched() {
    assertFalse(WeatherPlaceSearch.canSearch(" a "))
    assertTrue(WeatherPlaceSearch.canSearch("Au"))
  }

  @Test fun aSlowAnswerSaysSoAndStillArrives() = runBlocking {
    var slow = 0
    val release = CountDownLatch(1)
    val result = WeatherPlaceSearch.await(CoroutineScope(Dispatchers.Default), slowAfterMs = 20, giveUpAfterMs = 10_000,
        onSlow = { slow++; release.countDown() }) {
      release.await(5, TimeUnit.SECONDS)
      PlaceSearchResult.Found(listOf(boston))
    }
    assertEquals(PlaceSearchResult.Found(listOf(boston)), result)
    assertEquals(1, slow)
  }

  @Test fun aStuckRequestStopsWaitingWithoutBeingInterruptible() = runBlocking {
    val release = CountDownLatch(1)
    try {
      val result = WeatherPlaceSearch.await(CoroutineScope(Dispatchers.Default), slowAfterMs = 10, giveUpAfterMs = 40,
          onSlow = {}) { release.await(20, TimeUnit.SECONDS); PlaceSearchResult.NoMatches }
      assertEquals(PlaceSearchResult.Unavailable, result)
      assertEquals(1L, release.count)
    } finally { release.countDown() }
  }
}
