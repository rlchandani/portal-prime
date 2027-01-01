/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito

/**
 * Open-Meteo forecast parsing + URL building (no device/network needed).
 *
 * Timezone and locale are pinned so the day/hour labels and the "drop past hours"
 * cutoff are deterministic: the response carries local times (`timezone=auto`), which
 * the parser reads using the response offset when present, and the labels are locale-formatted.
 */
class WeatherTest {

  private lateinit var savedTz: TimeZone
  private lateinit var savedLocale: Locale
  private lateinit var savedClock: () -> Long
  @Volatile private var elapsed = 0L

  @Before
  fun pinZoneAndLocale() {
    savedTz = TimeZone.getDefault()
    savedLocale = Locale.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    Locale.setDefault(Locale.US)
    savedClock = Weather.elapsedMs
    Weather.elapsedMs = { elapsed }
  }

  @After
  fun restore() {
    TimeZone.setDefault(savedTz)
    Locale.setDefault(savedLocale)
    Weather.elapsedMs = savedClock
  }

  /** Epoch millis for a UTC wall-clock time like "2026-06-07T13:30". */
  private fun utc(stamp: String): Long =
      SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US)
          .apply { timeZone = TimeZone.getTimeZone("UTC") }
          .parse(stamp)!!
          .time

  // 7 daily entries; 18 hourly entries spanning 10:00 today → 03:00 tomorrow.
  private val sample =
      """
      {
        "daily": {
          "time": ["2026-06-07","2026-06-08","2026-06-09","2026-06-10","2026-06-11","2026-06-12","2026-06-13"],
          "weather_code": [0,1,2,3,45,61,71],
          "temperature_2m_max": [70.4,71.6,72.0,73.0,74.0,75.0,76.0],
          "temperature_2m_min": [50.6,51.0,52.0,53.0,54.0,55.0,56.0]
        },
        "hourly": {
          "time": [
            "2026-06-07T10:00","2026-06-07T11:00","2026-06-07T12:00","2026-06-07T13:00",
            "2026-06-07T14:00","2026-06-07T15:00","2026-06-07T16:00","2026-06-07T17:00",
            "2026-06-07T18:00","2026-06-07T19:00","2026-06-07T20:00","2026-06-07T21:00",
            "2026-06-07T22:00","2026-06-07T23:00","2026-06-08T00:00","2026-06-08T01:00",
            "2026-06-08T02:00","2026-06-08T03:00"
          ],
          "weather_code": [0,0,0,61,0,0,0,0,0,0,0,0,0,0,3,0,0,0],
          "temperature_2m": [50.0,51.0,52.0,60.4,61.6,63.0,64.0,65.0,66.0,67.0,68.0,69.0,70.0,71.0,72.0,73.0,74.0,75.0]
        }
      }
      """.trimIndent()

  @Test
  fun `daily labels today then weekday, temps rounded`() {
    val days = Weather.parseForecast(sample, utc("2026-06-07T13:30")).days
    assertEquals(7, days.size)
    assertEquals("Today", days[0].label)
    assertEquals(0, days[0].code)
    assertEquals(70, days[0].hi) // 70.4 -> 70
    assertEquals(51, days[0].lo) // 50.6 -> 51

    // Index > 0 is the weekday of that date (not "Today", never blank).
    val expectedWeekday =
        SimpleDateFormat("EEE", Locale.US)
            .format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse("2026-06-08")!!)
    assertEquals(expectedWeekday, days[1].label)
    assertNotEquals("Today", days[1].label)
  }

  @Test
  fun `hourly drops past hours, labels Now then clock, caps at 12`() {
    // now = 13:30 -> current hour starts at 13:00; earlier hours are dropped.
    val hours = Weather.parseForecast(sample, utc("2026-06-07T13:30")).hours
    assertEquals(12, hours.size) // 15 candidates from 13:00, capped to 12

    assertEquals("Now", hours[0].label)
    assertEquals(60, hours[0].temp) // 13:00, 60.4 -> 60
    assertEquals(61, hours[0].code) // weather_code flows through

    assertEquals("2 PM", hours[1].label) // 14:00
    assertEquals(62, hours[1].temp) // 61.6 -> 62

    // 12th kept entry is 00:00 the next day.
    assertEquals("12 AM", hours.last().label)
    assertEquals(3, hours.last().code)
  }

  @Test
  fun `Now selects the current hour at an exact hour boundary`() {
    val hours = Weather.parseForecast(sample, utc("2026-06-07T13:00")).hours
    assertEquals("Now", hours.first().label)
    assertEquals(60, hours.first().temp)
    assertEquals(61, hours.first().code)
    assertEquals("2 PM", hours[1].label)
  }

  @Test
  fun `current hour follows whole half and quarter hour location offsets`() {
    for (offset in listOf(0, -25200, 19800, 20700)) {
      val local = sample.replace("\"daily\": {", "\"utc_offset_seconds\": $offset, \"daily\": {")
      for (minute in listOf(0, 45)) {
        val now = utc("2026-06-07T13:00") - offset * 1000L + minute * 60_000L
        val hours = Weather.parseForecast(local, now).hours
        assertEquals("offset=$offset minute=$minute", 60, hours.first().temp)
        assertEquals("offset=$offset minute=$minute", 61, hours.first().code)
        assertEquals("offset=$offset minute=$minute", "2 PM", hours[1].label)
      }
    }
  }

  @Test
  fun `Now advances at midnight but retains the current hour just before it`() {
    val before = Weather.parseForecast(sample, utc("2026-06-08T00:00") - 1).hours
    assertEquals(71, before.first().temp)
    assertEquals("12 AM", before[1].label)
    val after = Weather.parseForecast(sample, utc("2026-06-08T00:00")).hours
    assertEquals("Now", after.first().label)
    assertEquals(72, after.first().temp)
    assertEquals(3, after.first().code)
    assertEquals("1 AM", after[1].label)
  }

  @Test
  fun `hourly labels use 24-hour clock when requested`() {
    val hours = Weather.parseForecast(sample, utc("2026-06-07T13:30"), use24Hour = true).hours
    assertEquals("Now", hours[0].label) // the hour it is
    assertEquals("14", hours[1].label) // 14:00 -> bare 24h hour
    assertEquals("00", hours.last().label) // midnight -> "00", not "12 AM"
  }

  @Test
  fun `hourly is empty when every hour is in the past`() {
    val hours = Weather.parseForecast(sample, utc("2030-01-01T00:00")).hours
    assertTrue(hours.isEmpty())
  }

  @Test
  fun `hourly current selection follows weather offset rather than device zone`() {
    val pacific = sample.replace("\"daily\": {", "\"utc_offset_seconds\": -25200, \"daily\": {")
    val hours = Weather.parseForecast(pacific, utc("2026-06-07T20:30")).hours
    assertEquals(60, hours.first().temp) // 13:00 Pacific, not 20:00 UTC.
    assertEquals("2 PM", hours[1].label)
  }

  // --- a number the service left empty ---

  /** [sample] with the [index]th value of [list] empty. */
  private fun gap(list: String, index: Int, section: String = "daily"): String {
    val root = org.json.JSONObject(sample)
    root.getJSONObject(section).getJSONArray(list).put(index, org.json.JSONObject.NULL)
    return root.toString()
  }

  @Test
  fun `a day with an empty number is left out and the others keep their names`() {
    val whole = Weather.parseForecast(sample, utc("2026-06-07T13:30"))
    for (list in listOf("weather_code", "temperature_2m_max", "temperature_2m_min")) for (empty in listOf(0, 3, 6)) {
      val read = Weather.parseForecast(gap(list, empty), utc("2026-06-07T13:30"))
      assertEquals("$list $empty", whole.days.filterIndexed { i, _ -> i != empty }, read.days)
      assertEquals("$list $empty", whole.hours, read.hours)
      assertEquals("$list $empty", whole.endsAt, read.endsAt)
    }
  }

  @Test
  fun `a today without numbers is not replaced by another day`() {
    val whole = Weather.parseForecast(sample, utc("2026-06-07T13:30"))
    assertEquals("Today", whole.today?.label)
    val read = Weather.parseForecast(gap("temperature_2m_max", 0), utc("2026-06-07T13:30"))
    assertEquals(null, read.today)
    assertNotEquals("Today", read.days.first().label)
    assertEquals("a gap later changes nothing", whole.today,
        Weather.parseForecast(gap("temperature_2m_max", 3), utc("2026-06-07T13:30")).today)
  }

  @Test
  fun `an hour with an empty number is left out`() {
    val now = utc("2026-06-07T13:30")
    val whole = Weather.parseForecast(sample, now).hours
    for (list in listOf("weather_code", "temperature_2m")) {
      // 16:00 is the seventh of the sample and the fourth shown; another one follows at the end.
      val middle = Weather.parseForecast(gap(list, 6, "hourly"), now).hours
      assertEquals(list, whole.filterIndexed { i, _ -> i != 3 }, middle.dropLast(1))
      assertEquals(list, "1 AM", middle.last().label)
      assertEquals("an hour that is over: $list", whole, Weather.parseForecast(gap(list, 0, "hourly"), now).hours)
      val late = utc("2026-06-08T01:00")
      assertEquals("the last one: $list", Weather.parseForecast(sample, late).hours.dropLast(1),
          Weather.parseForecast(gap(list, 17, "hourly"), late).hours)
    }
  }

  @Test
  fun `without numbers for this hour the next one keeps its time until it comes`() {
    val read = Weather.parseForecast(gap("temperature_2m", 3, "hourly"), utc("2026-06-07T13:30"))
    assertEquals("2 PM", read.hours.first().label)
    assertEquals("2 PM", read.startingAt(utc("2026-06-07T13:45")).hourLabels(use24Hour = false).first())
    assertEquals("Now", read.startingAt(utc("2026-06-07T14:00")).hourLabels(use24Hour = false).first())
    val later = Weather.parseForecast(gap("temperature_2m", 5, "hourly"), utc("2026-06-07T13:30"))
    assertEquals("a gap reached later", "4 PM", later.startingAt(utc("2026-06-07T15:15")).hours.first().label)
  }

  @Test
  fun `a forecast without a single day is none`() {
    val root = org.json.JSONObject(sample)
    root.getJSONObject("daily").put("weather_code", org.json.JSONArray(List(7) { org.json.JSONObject.NULL }))
    assertTrue(runCatching { Weather.parseForecast(root.toString(), utc("2026-06-07T13:30")) }.isFailure)
  }

  private fun solar(offset: Int, sunrise: String, sunset: String) =
      """{"utc_offset_seconds":$offset,"daily":{"sunrise":["$sunrise"],"sunset":["$sunset"]}}"""

  @Test
  fun `solar instants use location offset and labels retain the location clock`() {
    val sun = Weather.parseSunTimes(solar(-25200, "2026-06-07T06:30", "2026-06-07T20:30"))
    assertEquals(utc("2026-06-07T13:30"), sun.sunriseMillis)
    assertEquals(utc("2026-06-08T03:30"), sun.sunsetMillis)
    assertEquals("6:30 AM" to "8:30 PM", sun.formatted(false))
    assertEquals("06:30" to "20:30", sun.formatted(true))
    assertEquals(810, sun.minuteOfDay(utc("2026-06-07T20:30")))
    assertEquals(1230, sun.minuteOfDay(sun.sunsetMillis))
  }

  @Test
  fun `quarter hour offset crosses UTC date without changing solar labels`() {
    val sun = Weather.parseSunTimes(solar(20700, "2026-06-07T05:30", "2026-06-07T19:30"))
    assertEquals(utc("2026-06-06T23:45"), sun.sunriseMillis)
    assertEquals(utc("2026-06-07T13:45"), sun.sunsetMillis)
    assertEquals("05:30" to "19:30", sun.formatted(true))
    assertEquals(15, sun.minuteOfDay(utc("2026-06-06T18:30")))
  }

  @Test
  fun `parsed solar times remain stable when device timezone changes`() {
    val sun = Weather.parseSunTimes(solar(-25200, "2026-06-07T06:30", "2026-06-07T20:30"))
    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
    assertEquals("06:30" to "20:30", sun.formatted(true))
    assertEquals(810, sun.minuteOfDay(utc("2026-06-07T20:30")))
  }

  @Test
  fun `hourly offset is fixed across response DST boundaries`() {
    val pacific = sample.replace("\"daily\": {", "\"utc_offset_seconds\": -28800, \"timezone\": \"America/Los_Angeles\", \"daily\": {")
    // In June the IANA zone is -7; this response explicitly states -8.
    val hours = Weather.parseForecast(pacific, utc("2026-06-07T21:30"), true).hours
    assertEquals(60, hours.first().temp)
    assertEquals("14", hours[1].label)
  }

  @Test
  fun `cached forecast follows both clock formats without replacing weather data`() {
    val forecast = Weather.parseForecast(sample, utc("2026-06-07T13:30"), false)
    val original = forecast.hours.toList()

    assertEquals("Now", forecast.hourLabels(true).first())
    assertEquals("14", forecast.hourLabels(true)[1])
    assertEquals("00", forecast.hourLabels(true).last())
    assertEquals("2 PM", forecast.hourLabels(false)[1])
    assertEquals("12 AM", forecast.hourLabels(false).last())
    assertEquals(original, forecast.hours)

    val initially24 = Weather.parseForecast(sample, utc("2026-06-07T13:30"), true)
    assertEquals("2 PM", initially24.hourLabels(false)[1])
    assertEquals("14", initially24.hourLabels(true)[1])
  }

  @Test
  fun `cached hourly formatting retains provider time after device timezone changes`() {
    val json = sample.replace("\"daily\": {", "\"utc_offset_seconds\": 20700, \"daily\": {")
    val forecast = Weather.parseForecast(json, utc("2026-06-07T07:45"), false)
    TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))

    assertEquals("14", forecast.hourLabels(true)[1])
    assertEquals("00", forecast.hourLabels(true).last())
    assertEquals("2 PM", forecast.hourLabels(false)[1])
    assertEquals("12 AM", forecast.hourLabels(false).last())
  }

  @Test(expected = IllegalArgumentException::class)
  fun `out of range provider offset is rejected`() {
    Weather.parseSunTimes(solar(1000000, "2026-06-07T06:30", "2026-06-07T20:30"))
  }

  @Test
  fun `forecast url carries coordinates, span and the chosen unit`() {
    val f = Weather.forecastUrl(1.5, -2.25, fahrenheit = true)
    assertTrue(f.contains("latitude=1.5"))
    assertTrue(f.contains("longitude=-2.25"))
    assertTrue(f.contains("forecast_days=7"))
    assertTrue(f.contains("timezone=auto"))
    assertTrue(f.contains("temperature_unit=fahrenheit"))

    val c = Weather.forecastUrl(1.5, -2.25, fahrenheit = false)
    assertTrue(c.contains("temperature_unit=celsius"))
  }
  @Test fun `solar horizon carries both actual days using one response offset`() {
    val json = """{"utc_offset_seconds":-25200,"daily":{"sunrise":["2026-06-07T06:30","2026-06-08T06:32"],"sunset":["2026-06-07T20:30","2026-06-08T20:29"]}}"""
    val days = Weather.parseSunDays(json)
    assertEquals(2, days.size)
    assertEquals(utc("2026-06-08T13:32"), days[1].sunriseMillis)
    assertEquals(utc("2026-06-09T03:29"), days[1].sunsetMillis)
    assertEquals(days.first(), Weather.parseSunTimes(json))
  }

  @Test fun `empty solar horizon has no predicted events`() {
    assertTrue(Weather.parseSunDays("""{"utc_offset_seconds":0,"daily":{"sunrise":[],"sunset":[]}}""").isEmpty())
  }

  @Test(expected = IllegalArgumentException::class)
  fun `incomplete solar pair is rejected`() {
    Weather.parseSunDays("""{"utc_offset_seconds":0,"daily":{"sunrise":["2026-06-07T06:30"],"sunset":[]}}""")
  }

  @Test fun `solar horizon request expands days without another query or changing display fetch`() {
    assertTrue(Weather.sunTimesUrl(1.5, -2.25).endsWith("forecast_days=1"))
    assertTrue(Weather.sunTimesUrl(1.5, -2.25, 2).endsWith("forecast_days=2"))
    assertEquals(Weather.sunTimesUrl(1.5, -2.25), Weather.sunTimesUrl(1.5, -2.25, 2).replace("forecast_days=2", "forecast_days=1"))
  }


  @Test
  fun `daily rain chance is read when present and null when missing`() {
    assertEquals(null, Weather.parseForecast(sample, utc("2026-06-07T13:30")).days[0].rainChance)
    val withRain = sample.replace(
        "\"temperature_2m_min\": [50.6,51.0,52.0,53.0,54.0,55.0,56.0]",
        "\"temperature_2m_min\": [50.6,51.0,52.0,53.0,54.0,55.0,56.0],\n\"precipitation_probability_max\": [35.4,null,0,100,5,6,7]")
    val days = Weather.parseForecast(withRain, utc("2026-06-07T13:30")).days
    assertEquals(35, days[0].rainChance)
    assertEquals(null, days[1].rainChance)
    assertEquals(100, days[3].rainChance)
    assertTrue(Weather.forecastUrl(1.5, -2.25, fahrenheit = false).contains("precipitation_probability_max"))
  }

  // --- one forecast download for every card ---

  @Test
  fun `two forecast readers share one request`() {
    var requests = 0
    val url = Weather.forecastUrl(11.5, -2.25, fahrenheit = true)
    val first = Weather.sharedForecast(url, use24Hour = false) { requests++; sample }
    val second = Weather.sharedForecast(url, use24Hour = false) { requests++; sample }
    assertEquals(1, requests)
    assertEquals(first, second)
    assertEquals(70, second.days.first().hi)

    Weather.sharedForecast(Weather.forecastUrl(11.5, -2.25, fahrenheit = false), use24Hour = false) { requests++; sample }
    assertEquals("the other unit is its own request", 2, requests)
  }

  @Test
  fun `a failed or unreadable forecast is not kept`() {
    val url = Weather.forecastUrl(12.5, -2.25, fahrenheit = true)
    assertTrue(runCatching { Weather.sharedForecast(url, use24Hour = false) { error("offline") } }.isFailure)
    assertTrue(runCatching { Weather.sharedForecast(url, use24Hour = false) { "<html>sign in</html>" } }.isFailure)
    assertEquals(7, Weather.sharedForecast(url, use24Hour = false) { sample }.days.size)
  }

  @Test
  fun `another place forgets the shared forecast`() {
    var requests = 0
    val url = Weather.forecastUrl(13.5, -2.25, fahrenheit = true)
    Weather.sharedForecast(url, use24Hour = false) { requests++; sample }
    val prefs = ScreensaverTestPrefs()
    Mockito.`when`(prefs.context.getSharedPreferences("immortal_weather", Context.MODE_PRIVATE)).thenReturn(prefs)
    Weather.onPlaceChanged(prefs.context)
    Weather.sharedForecast(url, use24Hour = false) { requests++; sample }
    assertEquals(2, requests)
  }

  @Test
  fun `forecast readers at the same moment share one request`() {
    val url = Weather.forecastUrl(14.5, -2.25, fahrenheit = true)
    val readers = Executors.newFixedThreadPool(4)
    val entered = CountDownLatch(4)
    val release = CountDownLatch(1)
    val requests = AtomicInteger()
    try {
      val answers = (0 until 4).map {
        readers.submit<Weather.Forecast> {
          entered.countDown()
          Weather.sharedForecast(url, use24Hour = false) {
            requests.incrementAndGet()
            check(release.await(5, TimeUnit.SECONDS))
            sample
          }
        }
      }
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      release.countDown()
      answers.forEach { assertEquals(7, it.get(5, TimeUnit.SECONDS).days.size) }
      assertEquals(1, requests.get())
    } finally {
      release.countDown()
      readers.shutdownNow()
    }
  }

  /** A Portal with a chosen place and unit, so that nothing is looked up. */
  private fun portal(lat: Double): Context {
    val prefs = ScreensaverTestPrefs(mapOf("chosen_place" to "$lat,-2.25,Testville", "weather_unit" to "f"))
    listOf("immortal_weather", "immortal_settings").forEach {
      Mockito.`when`(prefs.context.getSharedPreferences(it, Context.MODE_PRIVATE)).thenReturn(prefs)
    }
    return prefs.context
  }

  @Test
  fun `the cards' own forecast call uses the shared answer until it is 30 seconds old, sleep included`() {
    val context = portal(15.5)
    val asked = mutableListOf<String>()
    Mockito.mockStatic(DateFormat::class.java).use {
      fun read() = Weather.fetchForecast(context) { url -> asked += url; sample }
      assertEquals(7, read()?.days?.size)
      elapsed += 29_999L
      assertEquals(7, read()?.days?.size)
      assertEquals(listOf(Weather.forecastUrl(15.5, -2.25, fahrenheit = true)), asked)
      // Elapsed time runs on in deep sleep, so hours asleep make the answer old.
      elapsed += 5 * 60 * 60 * 1000L
      read()
      assertEquals(2, asked.size)
    }
  }

  @Test
  fun `the cards' own forecast call does not keep a failure`() {
    val context = portal(16.5)
    Mockito.mockStatic(DateFormat::class.java).use {
      assertNull(Weather.fetchForecast(context) { error("offline") })
      assertEquals(7, Weather.fetchForecast(context) { sample }?.days?.size)
    }
  }

  // --- a forecast that is kept for a while ---

  @Test
  fun `a forecast ends at its location's midnight`() {
    val now = utc("2026-06-07T13:30")
    assertEquals(utc("2026-06-08T00:00"), Weather.parseForecast(sample, now).endsAt)
    val west = sample.replace("\"daily\": {", "\"utc_offset_seconds\": -25200, \"daily\": {")
    val forecast = Weather.parseForecast(west, now)
    assertEquals(utc("2026-06-08T07:00"), forecast.endsAt)
    assertEquals(60_000L, forecast.leftMs(utc("2026-06-08T06:59")))
    assertEquals(0L, forecast.leftMs(utc("2026-06-08T07:00")))
  }

  @Test
  fun `a day on which the clock changes ends at midnight, not an hour beside it`() {
    fun end(day: String, offset: Int, zone: String) = Weather.parseToday(
        """{"utc_offset_seconds":$offset,"timezone":"$zone","current":{"temperature_2m":50.0,"weather_code":0},
          "daily":{"time":["$day"],"temperature_2m_max":[60.0],"temperature_2m_min":[40.0]}}""").endsAt
    // Read just after midnight, before the change.
    assertEquals(utc("2026-03-09T07:00"), end("2026-03-08", -28800, "America/Los_Angeles"))
    assertEquals(utc("2026-11-02T08:00"), end("2026-11-01", -25200, "America/Los_Angeles"))
    assertEquals("an unknown zone: by the offset", utc("2026-03-09T08:00"), end("2026-03-08", -28800, "Nowhere/Land"))
  }

  @Test
  fun `sun times end at their location's midnight`() {
    val west = Weather.parseSunTimes(solar(-25200, "2026-06-07T06:30", "2026-06-07T20:30"))
    assertEquals(60_000L, west.leftMs(utc("2026-06-08T06:59")))
    assertEquals(0L, west.leftMs(utc("2026-06-08T07:00")))
    // A sunrise that is still the day before in UTC.
    val east = Weather.parseSunTimes(solar(20700, "2026-06-07T05:30", "2026-06-07T19:30"))
    assertEquals(0L, east.leftMs(utc("2026-06-07T18:15")))
  }

  @Test
  fun `sun times without a real day have no end`() {
    val polar = Weather.parseSunTimes(solar(3600, "1970-01-01T01:00", "1970-01-01T01:00"))
    assertNull(polar.leftMs(utc("2026-12-30T12:00")))
  }

  @Test
  fun `a kept hourly forecast starts at the hour it is now`() {
    val read = Weather.parseForecast(sample, utc("2026-06-07T13:30"))
    assertEquals(read, read.startingAt(utc("2026-06-07T13:59")))

    val later = read.startingAt(utc("2026-06-07T15:00"))
    assertEquals(10, later.hours.size)
    assertEquals("Now", later.hours.first().label)
    assertEquals("15:00, not 13:00", 63, later.hours.first().temp)
    assertEquals(listOf("Now", "4 PM", "5 PM"), later.hourLabels(false).take(3))
    assertEquals(read.days, later.days)

    assertTrue(read.startingAt(utc("2026-06-08T01:00")).hours.isEmpty())
  }

  @Test
  fun `every weather that has a name has a picture`() {
    val unknown = Weather.emoji(-1)
    val named = (0..99).filter { BriefingCopy.condition(it) != BriefingCopy.condition(-1) }
    assertEquals(emptyList<Int>(), named.filter { Weather.emoji(it) == unknown })
    for (code in 85..86) {
      assertEquals(Weather.emoji(73), Weather.emoji(code))
      assertEquals("the photo frame's drawn one", HearthWeather.SNOW, HearthWeather.parse("${Weather.emoji(code)} 31°")!!.first)
    }
  }
}
