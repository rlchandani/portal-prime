/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResume
import kotlinx.coroutines.delay

@Composable
internal fun ApprovedHomeWeather(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  var fahrenheit by remember { mutableStateOf(ImmortalSettings.useFahrenheit(context)) }
  var mode by remember { mutableStateOf(ImmortalSettings.load(context).weatherWidget) }
  var use24Hour by remember { mutableStateOf(ImmortalSettings.use24HourClock(context)) }
  OnResume {
    fahrenheit = ImmortalSettings.useFahrenheit(context)
    mode = ImmortalSettings.load(context).weatherWidget
    use24Hour = ImmortalSettings.use24HourClock(context)
  }
  val unit = fahrenheit
  val current = keptHomeWeather<Weather.Current>(unit) {
    readInUnit(unit, { ImmortalSettings.useFahrenheit(context) }, { fahrenheit = it }) { Weather.fetchCurrent(context) }
  }
  val kept = keptHomeWeather<Weather.Forecast>(unit, leftMs = { it.leftMs() }) {
    readInUnit(unit, { ImmortalSettings.useFahrenheit(context) }, { fahrenheit = it }) { Weather.fetchForecast(context) }
  }
  val quarter by produceHomeState(HomeWeatherHour.quarter(System.currentTimeMillis())) {
    while (true) {
      val now = System.currentTimeMillis()
      value = HomeWeatherHour.quarter(now)
      delay(HomeWeatherHour.nextCheckMs(now))
    }
  }
  val forecast = remember(kept, quarter) { kept?.startingAt(quarter) }
  // The picker's Weather preview shows this card's last reading instead of fetching its own.
  LaunchedEffect(current, forecast) { HomeWidgetSnapshots.publishWeather(current, forecast?.days?.firstOrNull()) }
  val hourLabels = remember(forecast, use24Hour) { forecast?.hourLabels(use24Hour).orEmpty() }
  Column(modifier.padding(30.dp)) {
    ApprovedHomeWidgetHeading("Weather", "weather") { context.openApprovedHomeSettings("weather") }
    Spacer(Modifier.height(22.dp))
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
      ApprovedWeatherNow(current, forecast?.days?.firstOrNull(), missingCity = "Weather unavailable")
      if (mode != ImmortalSettings.WIDGET_OFF) {
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (mode == ImmortalSettings.WIDGET_HOURLY) forecast?.hours?.take(5)?.forEachIndexed { index, it ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
              Text(hourLabels[index], color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp)
              Text(Weather.emoji(it.code), fontSize = 24.sp, lineHeight = 32.sp)
              Text("${it.temp}°", color = ApprovedHomePalette.Text, fontSize = 22.sp, lineHeight = 30.sp)
            }
          } else forecast?.days?.take(5)?.forEach {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
              Text(it.label, color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp)
              Text(Weather.emoji(it.code), fontSize = 24.sp, lineHeight = 32.sp)
              Text("${it.hi}°", color = ApprovedHomePalette.Text, fontSize = 22.sp, lineHeight = 30.sp)
              Text("${it.lo}°", color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp)
            }
          }
        }
      }
    }
  }
}

/**
 * What a Home card shows of one weather request: the last good answer, kept through failed refreshes for at most
 * [HomeWeatherKeep.KEEP_MS]. Another place ([produceHomeWeather]) or another [unit] starts from nothing.
 */
@Composable
internal fun <T : Any> keptHomeWeather(
    unit: Any?,
    once: Boolean = false,
    leftMs: (T) -> Long? = { null },
    load: suspend () -> T?,
): T? {
  // produceState keeps its value when only a key changes, so the unit also needs its own state.
  val kept = key(unit) {
    produceHomeWeather<HomeWeatherKeep<T>>(unit) {
      keepHomeWeather(once, nowMs = { SystemClock.elapsedRealtime() }, wait = { homeRefreshDelay(it) },
          leftMs = leftMs, load = load)
    }
  }
  return kept.value?.reading
}

/** The card's headline: temperature and sky, the place, and today's high and low. */
@Composable
internal fun ApprovedWeatherNow(current: Weather.Current?, today: Weather.DayForecast?, missingCity: String) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(current?.let { "${it.temp}°" } ?: "—", color = ApprovedHomePalette.Text,
        fontSize = 94.sp, lineHeight = 100.sp, fontWeight = FontWeight.Normal,
        letterSpacing = (-2).sp, modifier = Modifier.weight(1f))
    if (current == null || current.code in 0..3) {
      ApprovedHomeIcon("weather", Modifier.size(72.dp),
          if (com.immortal.launcher.ui.theme.LocalApprovedPalette.current.dark)
            androidx.compose.ui.graphics.Color(0xFFF4DB93) else androidx.compose.ui.graphics.Color(0xFF99610F))
    } else Text(Weather.emoji(current.code), fontSize = 60.sp)
  }
  Text(current?.city?.ifBlank { "Weather" } ?: missingCity,
      color = ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 34.sp,
      modifier = Modifier.padding(top = 18.dp))
  today?.let {
    Text("H: ${it.hi}° · L: ${it.lo}°", color = ApprovedHomePalette.Secondary,
        fontSize = 22.sp, lineHeight = 30.sp, modifier = Modifier.padding(top = 8.dp))
  }
}
