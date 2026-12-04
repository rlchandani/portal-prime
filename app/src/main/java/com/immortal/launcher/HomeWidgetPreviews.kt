/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Add a widget" previews for kinds whose real widget fetches or polls (Home UX #4, mock h4-after):
 * the widget's own layout over what Home already knows — the last reading the real widget showed
 * ([HomeWidgetSnapshots]), the saved settings (read once on IO) and in-memory call presence. Nothing
 * here starts a network request or a refresh loop. Display-only: the picker frame blocks taps.
 */
@Composable
internal fun HomeCachedWidgetPreview(kind: String, modifier: Modifier = Modifier) {
  val guestContent = GuestPolicy.homeWidgetContent(kind)
  if (guestContent != null && rememberGuestHides(guestContent)) {
    GuestNeutralCard(modifier)
    return
  }
  when (kind) {
    HomeWidgetStore.KIND_WEATHER -> WeatherPreview(modifier)
    HomeWidgetStore.KIND_CALENDAR -> CalendarPreview(modifier)
    HomeWidgetStore.KIND_HA -> HaPreview(modifier)
    HomeWidgetStore.KIND_CALLS -> CallsHomeWidget(modifier, refreshPresence = false)
    else -> HomeStaticWidgetPreview(kind, modifier)
  }
}

@Composable
private fun WeatherPreview(modifier: Modifier) {
  val context = LocalContext.current
  val reading by HomeWidgetSnapshots.weather.collectAsState()
  Column(modifier.padding(30.dp)) {
    ApprovedHomeWidgetHeading("Weather", "weather") { context.openApprovedHomeSettings("weather") }
    Spacer(Modifier.height(22.dp))
    // Nothing read yet (no Weather card on Home this session): say what it shows, not "unavailable".
    ApprovedWeatherNow(reading?.current, reading?.today, missingCity = "Your local weather")
  }
}

@Composable
private fun CalendarPreview(modifier: Modifier) {
  val context = LocalContext.current
  val url by produceState<String?>(null) {
    value = withContext(Dispatchers.IO) { ScreensaverConfig.load(context).calendarUrl.orEmpty() }
  }
  val reading by HomeWidgetSnapshots.calendar.collectAsState()
  Column(modifier.padding(30.dp)) {
    ApprovedHomeWidgetHeading("Calendar", "calendar") { context.openApprovedHomeSettings("calendar") }
    Spacer(Modifier.height(22.dp))
    val source = url ?: return@Column
    if (source.isBlank()) {
      ApprovedCalendarSetup { context.openApprovedHomeSettings("calendar-url") }
      return@Column
    }
    val rows = HomeWidgetSnapshots.calendarFor(source, reading)
    when {
      rows == null -> ApprovedHomeWidgetMessage("Your upcoming events appear here.")
      rows.isEmpty() -> ApprovedHomeWidgetMessage("No upcoming events")
      else -> Column(verticalArrangement = Arrangement.spacedBy(23.dp)) {
        rows.take(PREVIEW_EVENTS).forEach { ApprovedCalendarRow(it) }
      }
    }
  }
}

/** What the saved Home Assistant settings say the card shows; read once on IO. */
private data class HaPreviewState(
    val dashboard: Boolean,
    val controlCenter: Boolean,
    val configured: Boolean,
    val entities: List<String>,
)

private fun readHaPreview(context: Context): HaPreviewState = HaPreviewState(
    dashboard = HomeDashboardConfig.configured(context),
    controlCenter = haWidgetTarget(context) == HomeRefinements.HaWidgetTarget.CONTROL_CENTER,
    configured = HaConfig.isConfigured(context),
    entities = HaConfig.entities(context).map { it.name.ifBlank { it.entityId } },
)

@Composable
private fun HaPreview(modifier: Modifier) {
  val context = LocalContext.current
  val state by produceState<HaPreviewState?>(null) { value = withContext(Dispatchers.IO) { readHaPreview(context) } }
  val open = { context.openApprovedHomeSettings("ha") }
  ImmortalWidgetShell(title = "Home Assistant", openPage = "ha", modifier = modifier, scrollContent = false) {
    val ha = state ?: return@ImmortalWidgetShell
    when {
      ha.dashboard -> HaDashboardBody(if (ha.controlCenter) "Open Home Control" else "Open dashboard", open)
      !ha.configured -> HaConnectPrompt(open)
      ha.entities.isEmpty() -> ApprovedHomeWidgetMessage("Add entities to control")
      else -> HaEntityNames(ha.entities)
    }
  }
}

/** The pinned entities as the card's tiles, by name; their live state needs the card's own poll. */
@Composable
private fun HaEntityNames(names: List<String>) {
  Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    names.take(PREVIEW_HA_TILES).chunked(2).forEach { pair ->
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        pair.forEach { name ->
          Box(Modifier.weight(1f).heightIn(min = 96.dp).clip(RoundedCornerShape(17.dp))
              .background(ApprovedHomePalette.Chrome).padding(20.dp), contentAlignment = Alignment.BottomStart) {
            Text(name, color = ApprovedHomePalette.Text, fontSize = 22.sp, lineHeight = 28.sp,
                fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
          }
        }
        if (pair.size == 1) Spacer(Modifier.weight(1f))
      }
    }
  }
}

private const val PREVIEW_EVENTS = 2
private const val PREVIEW_HA_TILES = 4
