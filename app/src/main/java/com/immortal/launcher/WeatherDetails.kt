/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What "Weather in full" lists, from the forecast Home's Weather card already holds. Pure. */
internal object WeatherDetails {
  /** One day. [rain] is null when the forecast has no chance for it. */
  data class Day(val label: String, val emoji: String, val high: String, val low: String, val rain: String?, val spoken: String)

  data class Hour(val label: String, val emoji: String, val temp: String, val spoken: String)

  /** Every day of the forecast; none once its first day is over, because "Today" would then be yesterday. */
  fun days(forecast: Weather.Forecast?, nowMillis: Long): List<Day> {
    if (forecast == null || forecast.endsAt?.let { nowMillis >= it } == true) return emptyList()
    return forecast.days.map { day ->
      Day(label = day.label, emoji = Weather.emoji(day.code), high = "${day.hi}°", low = "${day.lo}°",
          rain = day.rainChance?.let { "Rain $it%" },
          spoken = listOfNotNull(day.label, BriefingCopy.condition(day.code), "high ${day.hi}°", "low ${day.lo}°",
              day.rainChance?.let { "chance of rain $it%" }).joinToString(", "))
    }
  }

  /** The hours the forecast still has, starting with "Now" when it has numbers for it (at most 12). */
  fun hours(forecast: Weather.Forecast?, use24Hour: Boolean): List<Hour> {
    if (forecast == null) return emptyList()
    return forecast.hours.zip(forecast.hourLabels(use24Hour)) { hour, label ->
      Hour(label = label, emoji = Weather.emoji(hour.code), temp = "${hour.temp}°",
          spoken = "$label, ${BriefingCopy.condition(hour.code)}, ${hour.temp}°")
    }
  }

  fun title(city: String?): String = if (city.isNullOrBlank()) "Weather" else "Weather in ${city.trim()}"
}

/**
 * The sheet behind Home's Weather card. [forecast] is the card's own and follows it: it becomes null at the location's
 * midnight or after three hours without an answer, also while the sheet is open or closing.
 */
@Composable
internal fun WeatherDetailsSheet(
    city: String?,
    forecast: Weather.Forecast?,
    nowMillis: Long,
    use24Hour: Boolean,
    onDismiss: () -> Unit,
) {
  val days = remember(forecast, nowMillis) { WeatherDetails.days(forecast, nowMillis) }
  val hours = remember(forecast, use24Hour) { WeatherDetails.hours(forecast, use24Hour) }
  ApprovedHomeDialog(WeatherDetails.title(city), onDismiss) {
    if (days.isEmpty()) {
      ApprovedHomeWidgetMessage("The forecast isn’t here yet. It appears by itself once it has loaded.")
    } else {
      Column(Modifier.fillMaxWidth()) { days.forEach { WeatherDayRow(it) } }
      if (hours.isNotEmpty()) {
        Text("Next hours", color = ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 34.sp,
            fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 12.dp))
        hours.chunked(HOURS_PER_ROW).forEach { WeatherHoursRow(it) }
      }
    }
  }
}

/** Shares of the width, not fixed widths, so nothing is cut at a large text size on the Mini. */
@Composable
private fun WeatherDayRow(day: WeatherDetails.Day) {
  Row(Modifier.fillMaxWidth().remoteStop().heightIn(min = 52.dp).clearAndSetSemantics { contentDescription = day.spoken },
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(day.label, color = ApprovedHomePalette.Text, fontSize = 24.sp, lineHeight = 32.sp, modifier = Modifier.weight(1.2f))
    Text(day.emoji, fontSize = 26.sp, lineHeight = 34.sp, modifier = Modifier.weight(.6f))
    Text(day.rain.orEmpty(), color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp,
        modifier = Modifier.weight(1.4f))
    Text(day.high, color = ApprovedHomePalette.Text, fontSize = 24.sp, lineHeight = 32.sp, textAlign = TextAlign.End,
        modifier = Modifier.weight(.8f))
    Text(day.low, color = ApprovedHomePalette.Secondary, fontSize = 24.sp, lineHeight = 32.sp, textAlign = TextAlign.End,
        modifier = Modifier.weight(.8f))
  }
}

@Composable
private fun WeatherHoursRow(hours: List<WeatherDetails.Hour>) {
  Row(Modifier.fillMaxWidth().remoteStop(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    hours.forEach { hour ->
      Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = hour.spoken },
          horizontalAlignment = Alignment.CenterHorizontally) {
        Text(hour.label, color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp)
        Text(hour.emoji, fontSize = 24.sp, lineHeight = 32.sp)
        Text(hour.temp, color = ApprovedHomePalette.Text, fontSize = 22.sp, lineHeight = 30.sp)
      }
    }
    // A short last row keeps the columns of the row above.
    repeat(HOURS_PER_ROW - hours.size) { Spacer(Modifier.weight(1f)) }
  }
}

/** A row a remote can step to, which scrolls the sheet to it. By touch it is never focused, so nothing lights up. */
@Composable
private fun Modifier.remoteStop(): Modifier {
  val input = LocalInputModeManager.current
  var focused by remember { mutableStateOf(false) }
  return background(if (focused) ApprovedHomePalette.Chrome else Color.Transparent, RoundedCornerShape(12.dp))
      .onFocusChanged { focused = it.isFocused }
      .focusProperties { canFocus = input.inputMode != InputMode.Touch }
      .focusable()
}

private const val HOURS_PER_ROW = 6
