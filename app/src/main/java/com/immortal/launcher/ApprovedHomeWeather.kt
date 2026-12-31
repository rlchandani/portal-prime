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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResume
import kotlin.math.roundToInt
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.delay

@Composable
internal fun ApprovedHomeWeather(modifier: Modifier = Modifier, onEnterEdit: (() -> Unit)? = null) {
  val context = LocalContext.current
  // Followed live: all of these can be changed from the phone or another Portal while Home is open.
  var fahrenheit by rememberFahrenheitOnHome()
  val use24Hour = rememberUse24OnHome()
  val mode by rememberPreferenceSnapshot(ImmortalSettings.PREFS) { ImmortalSettings.load(it).weatherWidget }
  val showRain by rememberPreferenceSnapshot(ImmortalSettings.PREFS) { ImmortalSettings.load(it).weatherRainChance }
  val full by rememberPreferenceSnapshot(WeatherFullConfig.PREFS) { WeatherFullConfig.load(it).enabled }
  var showFull by remember { mutableStateOf(false) }
  // Switched off from the phone while the sheet is open: it must not come back with the next switching on.
  LaunchedEffect(full) { if (!full) showFull = false }
  val unit = fahrenheit
  val answer = answeredHomeWeather<Weather.Current>(unit) {
    readInUnit(unit, { ImmortalSettings.useFahrenheit(context) }, { fahrenheit = it }) { Weather.fetchCurrent(context) }
  }
  val current = answer.reading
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
  LaunchedEffect(current, forecast) { HomeWidgetSnapshots.publishWeather(current, forecast?.today) }
  val hourLabels = remember(forecast, use24Hour) { forecast?.hourLabels(use24Hour).orEmpty() }
  val rain = if (showRain) RainChance.today(forecast, quarter) else null
  val scroll = rememberScrollState()
  // The card's own click takes the hold away from the card behind it, so it passes the hold on to Customize.
  // In Customize the card is only moved and sized.
  val opens = full && !LocalWidgetEditing.current
  Column(modifier.then(if (!opens) Modifier else Modifier.tvFocusable(RoundedCornerShape(24.dp), focusScale = 1f,
      ringColor = ApprovedHomePalette.Accent, onLongClick = onEnterEdit, onLongClickLabel = "Customize Home") { showFull = true }).padding(30.dp)) {
    ApprovedHomeWidgetHeading("Weather", "weather") { context.openApprovedHomeSettings("weather") }
    Spacer(Modifier.height(22.dp))
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
      ApprovedWeatherNow(current, forecast?.today, missingCity = answer.missing,
          rain = rain, viewportPx = { scroll.viewportSize }, scrolledPx = { scroll.value })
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
  if (full && showFull) WeatherDetailsSheet(current?.city, forecast, quarter, use24Hour) { showFull = false }
}

/** The temperature unit, followed live; on Automatic it goes by the Portal's region, read again on resume. */
@Composable
internal fun rememberFahrenheitOnHome(): MutableState<Boolean> {
  val context = LocalContext.current
  val saved by rememberPreferenceSnapshot(ImmortalSettings.PREFS) { ImmortalSettings.load(it).weatherUnit }
  val fahrenheit = remember { mutableStateOf(ImmortalSettings.useFahrenheit(context)) }
  OnResume { fahrenheit.value = ImmortalSettings.useFahrenheit(context) }
  LaunchedEffect(saved) { fahrenheit.value = ImmortalSettings.useFahrenheit(context) }
  return fahrenheit
}

/**
 * What a Home card shows of one weather request: the last good answer, kept through failed refreshes for at most
 * [HomeWeatherKeep.KEEP_MS], or with [outlasts] until the next answer. Another place ([produceHomeWeather]) or another [unit] starts from nothing.
 */
@Composable
internal fun <T : Any> keptHomeWeather(
    unit: Any?,
    once: Boolean = false,
    leftMs: (T) -> Long? = { null },
    outlasts: Boolean = false,
    load: suspend () -> T?,
): T? {
  // produceState keeps its value when only a key changes, so the unit also needs its own state.
  val kept = key(unit) {
    produceHomeWeather<HomeWeatherKeep<T>>(unit) {
      keepHomeWeather(once, nowMs = { SystemClock.elapsedRealtime() }, wait = { homeRefreshDelay(it) },
          leftMs = leftMs, outlasts = outlasts, load = load)
    }
  }
  return kept.value?.reading
}

/** A [reading] to show, or without one what to say instead: only a request that [failed] makes the weather unavailable. */
internal data class HomeWeatherAnswer<out T : Any>(val reading: T?, val failed: Boolean) {
  val missing: String get() = if (failed) "Weather unavailable" else "Loading…"
}

/**
 * [keptHomeWeather] that also knows whether the last request failed. Another unit or place has not failed yet. The old
 * reading isn't converted to the new unit meanwhile: it is in whole degrees, so the result would often be one off.
 */
@Composable
internal fun <T : Any> answeredHomeWeather(unit: Any?, load: suspend () -> T?): HomeWeatherAnswer<T> {
  var failed by remember(unit, Weather.placeRevision) { mutableStateOf(false) }
  val reading = keptHomeWeather<T>(unit) { load().also { failed = it == null } }
  return HomeWeatherAnswer(reading, failed)
}

/**
 * The forecast of a card that reads it once per visit, and again when its day is over. High and low are that day's, so
 * they go with it: nothing on the card would say that they are yesterday's.
 */
@Composable
internal fun homeDayForecast(unit: Any?, load: suspend () -> Weather.Forecast?): Weather.Forecast? =
    keptHomeWeather(unit, once = true, leftMs = { it.leftMs() }, load = load)

/**
 * Sunrise and sunset, read once per visit and again when their day is over. Yesterday's stay up until then: they differ
 * by a minute or two. The answer is in the UTC offset of the moment it was read, so it is read anew when that changes.
 */
@Composable
internal fun homeSunTimes(clock: State<Date>, load: suspend () -> Weather.SunTimes?): Weather.SunTimes? {
  val utcOffset = rememberByMinute(clock) { TimeZone.getDefault().getOffset(it) }.value
  return keptHomeWeather(utcOffset, once = true, leftMs = { it.leftMs() }, outlasts = true, load = load)
}

/**
 * The card's headline: temperature and sky, the place, and today's high and low, with the chance of [rain] beside them
 * when there is one and it can be seen whole in the [viewportPx] of the scrolling part around it. The place is left out
 * where that part would cut it, until it is scrolled by [scrolledPx].
 */
@Composable
internal fun ApprovedWeatherNow(
    current: Weather.Current?,
    today: Weather.DayForecast?,
    missingCity: String,
    rain: Int? = null,
    viewportPx: () -> Int = { 0 },
    scrolledPx: () -> Int = { 0 },
) {
  var placeBottomPx by remember { mutableIntStateOf(0) }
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
      // Its room stays, so the lines below don't move up and get cut instead. A message is always shown.
      modifier = Modifier.onPlaced { placeBottomPx = it.positionInParent().y.roundToInt() + it.size.height }
          .drawWithContent {
            if (current == null || weatherPlaceShown(placeBottomPx, viewportPx(), scrolledPx())) drawContent()
          }.padding(top = 18.dp))
  today?.let {
    val range = "H: ${it.hi}° · L: ${it.lo}°"
    if (rain == null) WeatherRange(range) else WeatherRangeWithRain(range, rain, viewportPx)
  }
}

/** Whether the place's name ending at [bottomPx] is drawn: not where [viewportPx] cuts it, unless scrolled there. */
internal fun weatherPlaceShown(bottomPx: Int, viewportPx: Int, scrolledPx: Int): Boolean =
    viewportPx <= 0 || scrolledPx > 0 || bottomPx <= viewportPx

@Composable
private fun WeatherRange(text: String, modifier: Modifier = Modifier) {
  Text(text, color = ApprovedHomePalette.Secondary,
      fontSize = RANGE_SIZE, lineHeight = 30.sp, modifier = modifier.padding(top = 8.dp))
}

/** [range] with the chance of rain on the same line, or [range] alone where that would wrap or be cut off. */
@Composable
private fun WeatherRangeWithRain(range: String, rain: Int, viewportPx: () -> Int) {
  val full = RainChance.line(range, rain)
  val measurer = rememberTextMeasurer()
  val style = LocalTextStyle.current
  val density = LocalDensity.current
  val textPx = remember(full, measurer, style, density) {
    measurer.measure(full, style.merge(TextStyle(fontSize = RANGE_SIZE)), softWrap = false, maxLines = 1).size.width
  }
  var room by remember { mutableStateOf<RainChance.Room?>(null) }
  WeatherRange(if (RainChance.fits(textPx, room, viewportPx())) full else range, Modifier.fillMaxWidth().onPlaced {
    room = RainChance.Room(widthPx = it.size.width, bottomPx = it.positionInParent().y.roundToInt() + it.size.height)
  })
}

private val RANGE_SIZE = 22.sp
