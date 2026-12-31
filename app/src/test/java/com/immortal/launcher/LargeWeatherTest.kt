/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.time.Instant
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** "Larger weather": the temperature now with today's high and low, from one request. */
class LargeWeatherTest {
  private fun answer(temp: Double = 71.6, hi: String = "78.4", lo: String = "59.5", offset: Int = -28_800) = """
      {"utc_offset_seconds":$offset,"current":{"temperature_2m":$temp,"weather_code":2},
       "daily":{"time":["2026-12-22"],"temperature_2m_max":[$hi],"temperature_2m_min":[$lo]}}"""

  private val midday = Instant.parse("2026-12-22T20:00:00Z").toEpochMilli()

  @Test fun nowHighAndLowComeFromOneAnswer() {
    val today = Weather.parseToday(answer())
    assertEquals("🌤️ 72°", LargeWeather.now(today))
    assertEquals("H: 78° · L: 60°", LargeWeather.range(today, midday))
  }

  @Test fun theUrlAsksForTodayAtThePlaceInTheHouseholdsUnit() {
    val url = Weather.todayUrl(42.5, -71.0, fahrenheit = true)
    listOf("latitude=42.5", "longitude=-71.0", "current=temperature_2m,weather_code",
        "daily=temperature_2m_max,temperature_2m_min", "forecast_days=1", "timezone=auto",
        "temperature_unit=fahrenheit").forEach { assertTrue(it, it in url) }
    assertTrue("temperature_unit=celsius" in Weather.todayUrl(42.5, -71.0, fahrenheit = false))
  }

  @Test fun theRangeAlwaysHoldsTheTemperatureShownBesideIt() {
    assertEquals("H: 81° · L: 60°", LargeWeather.range(Weather.parseToday(answer(temp = 81.0)), midday))
    assertEquals("H: 78° · L: 50°", LargeWeather.range(Weather.parseToday(answer(temp = 50.0)), midday))
  }

  @Test fun yesterdaysRangeGoesAtTheLocationsMidnight() {
    val today = Weather.parseToday(answer())
    val midnight = Instant.parse("2026-12-23T08:00:00Z").toEpochMilli()
    assertEquals("H: 78° · L: 60°", LargeWeather.range(today, midnight - 1))
    assertNull(LargeWeather.range(today, midnight))
    assertNull(LargeWeather.range(null, midday))
  }

  @Test fun aRangeThatIsMissingLeavesTheTemperature() {
    val today = Weather.parseToday(answer(hi = "null"))
    assertEquals("🌤️ 72°", LargeWeather.now(today))
    assertNull(LargeWeather.range(today, midday))
    val noDaily = Weather.parseToday("""{"current":{"temperature_2m":3,"weather_code":71}}""")
    assertEquals("🌨️ 3°", LargeWeather.now(noDaily))
    assertNull(LargeWeather.range(noDaily, midday))
  }

  @Test fun theTextGrowsWithTheScreen() {
    assertEquals(36f, LargeWeather.textSp(800f), 0f)
    assertEquals(36f, LargeWeather.textSp(540f), 0f)
    assertEquals(51.2f, LargeWeather.textSp(1137f), .1f)
    listOf(540f, 800f, 1280f).forEach { screen ->
      listOf(60, 100, 160, 300).forEach { face ->
        assertTrue("larger than the small weather at $face %", LargeWeather.textSp(screen, face) > 22f * face / 100)
      }
    }
    assertEquals("a huge face doesn't multiply it", 36f, LargeWeather.textSp(800f, 120), 0f)
  }

  @Test fun yesterdaysRangeLeavesSplitGlanceWithTheMinute() {
    val source = java.io.File("src/main/java/com/immortal/launcher/SplitGlancePanel.kt").takeIf { it.exists() }
        ?: java.io.File("app/src/main/java/com/immortal/launcher/SplitGlancePanel.kt")
    val tick = source.readText().substringAfter("private val tick").substringBefore("postDelayed")
    assertTrue("showRange(LargeWeather.range(today, now.time))" in tick)
  }

  @Test fun onlyTheRequestInUseIsMade() {
    val large = fetched(large = true)
    assertEquals(listOf("today"), large.first)
    assertEquals("🌤️ 72°", large.second)
    val small = fetched(large = false)
    assertEquals(listOf("small"), small.first)
    assertEquals("☀️ 72°", small.second)
  }

  /** One refresh of the real renderer: what it fetched, and the text it will show. */
  private fun fetched(large: Boolean): Pair<List<String>, String> {
    val asked = ArrayList<String>()
    val context = Mockito.mock(Context::class.java)
    val main = Mockito.mock(Looper::class.java)
    var text = ""
    Mockito.mockStatic(Looper::class.java).use { loops ->
      loops.`when`<Looper> { Looper.getMainLooper() }.thenReturn(main)
      Mockito.mockConstruction(Handler::class.java) { h, _ ->
        Mockito.`when`(h.post(Mockito.any(Runnable::class.java))).thenAnswer { (it.arguments[0] as Runnable).run(); true }
      }.use {
        val renderer = FaceRenderer(context, weatherFetch = { asked += "small"; "☀️ 72°" }, elapsedRealtime = { 0L },
            todayFetch = { asked += "today"; Weather.parseToday(answer()) })
        try {
          fun field(name: String) = renderer.javaClass.getDeclaredField(name).apply { isAccessible = true }
          fun set(name: String, value: Any?) = field(name).set(renderer, value)
          fun get(name: String): Any? = field(name).get(renderer)
          val io = Mockito.mock(ExecutorService::class.java)
          Mockito.`when`(io.submit(Mockito.any(Runnable::class.java))).thenAnswer {
            (it.arguments[0] as Runnable).run(); Mockito.mock(Future::class.java)
          }
          (get("work") as FaceRendererWorkState).start()
          set("io", io)
          set("weatherView", Mockito.mock(android.widget.TextView::class.java))
          set("largeWeather", large)
          (get("refreshWeather") as Runnable).run()
          text = get("weatherText") as String
        } finally { renderer.stop() }
      }
    }
    return asked to text
  }
}
