/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import com.immortal.launcher.ui.components.OnResume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The card's last read. [events] are everything the feed returned, already as the household may see them
 * ([WhosThereContent.forShared]): a private title is not even kept. What they mean now ("Today", over or not) is worked
 * out from the clock, not here.
 */
internal data class HomeCalendarState(
    val url: String? = null,
    val events: List<CalendarFeed.Event> = emptyList(),
    val unavailable: Boolean = false,
    val refreshing: Boolean = false,
) {
  /** Whether to say that the last read failed. With no [rows] to show, a new try says "Loading" instead. */
  fun showsUnavailable(rows: List<HomePresentationCalendar.Row>): Boolean = unavailable && (!refreshing || rows.isNotEmpty())

  companion object {
    fun of(url: String, result: CalendarFeed.Result) =
        HomeCalendarState(url, result.events.map(WhosThereContent::forShared), result.unavailable)
  }
}

/** Uses the existing feed and grouping rules, rendered with the approved card anatomy. */
@Composable
internal fun ApprovedHomeCalendar(modifier: Modifier = Modifier, onEnterEdit: (() -> Unit)? = null) {
  val context = LocalContext.current
  var url by remember { mutableStateOf(ScreensaverConfig.load(context).calendarUrl) }
  var use24 by remember { mutableStateOf(ImmortalSettings.use24HourClock(context)) }
  // Followed live: it can be switched from the phone while Home is open.
  val week by rememberPreferenceSnapshot(CalendarWeekConfig.PREFS) { CalendarWeekConfig.load(it).enabled }
  val home by WhosThere.homeView.collectAsState()
  val opens = CalendarWeek.opens(week, url, home)
  var showWeek by remember { mutableStateOf(false) }
  // Switched off, the calendar removed, or a personal Home came up, while the sheet is open: it must not come back by itself later.
  LaunchedEffect(opens) { if (!opens) showWeek = false }
  OnResume {
    url = ScreensaverConfig.load(context).calendarUrl
    use24 = ImmortalSettings.use24HourClock(context)
  }
  var refreshRequest by remember { mutableIntStateOf(0) }
  var requestPending by remember { mutableStateOf(false) }
  val nextRefresh = remember(url, refreshRequest) { longArrayOf(0L) }
  val state by produceHomeState(HomeCalendarState(), url, refreshRequest) {
    val sourceUrl = url
    if (sourceUrl.isNullOrBlank()) {
      value = HomeCalendarState(url = sourceUrl)
      requestPending = false
      return@produceHomeState
    }
    while (true) {
      val remaining = nextRefresh[0] - SystemClock.elapsedRealtime()
      if (remaining > 0) delay(remaining)
      value = if (value.url == sourceUrl) value.copy(refreshing = true)
          else HomeCalendarState(url = sourceUrl, refreshing = true)
      val forceRefresh = requestPending && nextRefresh[0] == 0L
      value = withContext(Dispatchers.IO) {
        HomeCalendarState.of(sourceUrl,
            CalendarFeed.read(sourceUrl, System.currentTimeMillis(), forceRefresh = forceRefresh))
      }
      requestPending = false
      nextRefresh[0] = SystemClock.elapsedRealtime() + 30L * 60 * 1000
    }
  }
  // A changed source must never briefly show the previous calendar's rows.
  val current = if (state.url == url) state else HomeCalendarState(url, refreshing = !url.isNullOrBlank())
  // From the kept events, without another download: "Tomorrow" is "Today" at midnight, and what is over goes.
  val clock = rememberWallClockMinute(running = LocalApprovedLauncherPageActive.current)
  val rows = rememberByMinute(clock, current.events, use24) { now ->
    HomePresentationCalendar.prepare(current.events, now, use24)
  }.value
  val unavailable = current.showsUnavailable(rows)
  val busy = current.refreshing || requestPending
  // The picker's Calendar preview shows this card's last good read instead of fetching its own.
  LaunchedEffect(current, rows) {
    if (!current.refreshing) HomeWidgetSnapshots.publishCalendar(current.url.orEmpty(), rows, current.unavailable)
  }
  // The card's own click takes the hold away from the card behind it, so it passes the hold on to Customize.
  Column(modifier.then(if (!opens) Modifier else Modifier.tvFocusable(RoundedCornerShape(24.dp), focusScale = 1f,
      ringColor = ApprovedHomePalette.Accent, onLongClick = onEnterEdit) { showWeek = true }).padding(30.dp)) {
    ApprovedHomeWidgetHeading("Calendar", "calendar") { context.openApprovedHomeSettings("calendar") }
    Spacer(Modifier.height(22.dp))
    LazyColumn(Modifier.weight(1f).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(23.dp)) {
      if (!url.isNullOrBlank() && unavailable) {
        item(key = "unavailable", contentType = "status") {
          Text(if (rows.isEmpty()) "Calendar unavailable" else "Couldn’t refresh. Showing saved events.",
              color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp)
        }
      }
      when {
        url.isNullOrBlank() -> item(key = "setup", contentType = "empty") {
          ApprovedCalendarSetup { context.openApprovedHomeSettings("calendar-url") }
        }
        rows.isEmpty() && !unavailable -> item(key = "empty", contentType = "empty") {
          Text(if (current.refreshing) "Loading calendar…" else "No upcoming events", color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp)
        }
        rows.isNotEmpty() -> items(rows, key = { it.key }, contentType = { "event" }) { row -> ApprovedCalendarRow(row) }
      }
      if (!url.isNullOrBlank()) {
        item(key = "refresh", contentType = "action") {
          ApprovedHomeTextButton(
              if (busy) "Refreshing…" else if (unavailable) "Try again" else "Refresh",
              // A second tap on the resting button must not open the week behind it.
              if (opens && busy) Modifier.blockScrimTaps() else Modifier,
              enabled = !busy,
          ) {
            if (!busy && !requestPending) {
              requestPending = true
              refreshRequest++
            }
          }
        }
      }
    }
  }
  if (opens && showWeek) CalendarWeekSheet(current.events, unavailable, current.refreshing, use24) { showWeek = false }
}

/** The calendar's empty state: what the card is for, and the one action that sets it up. */
@Composable
internal fun ApprovedCalendarSetup(onAdd: () -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(23.dp)) {
    Text("Add your calendar", color = ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 34.sp)
    Text("See your upcoming events here.", color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp)
    ApprovedHomePillButton("Add calendar", onClick = onAdd)
  }
}

/** One upcoming event: its when-line over the title beside the accent rail. */
@Composable
internal fun ApprovedCalendarRow(row: HomePresentationCalendar.Row) {
  Column {
    Text(row.kicker,
        color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp)
    Spacer(Modifier.height(10.dp))
    // Size the accent rail to the title, not a fixed 67dp: a 1-line event is ~32dp, so the old
    // fixed bar dangled ~35dp below it. IntrinsicSize.Min + fillMaxHeight make the bar match the
    // title's real height for both 1- and 2-line events.
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
      Box(Modifier.width(4.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp))
          .background(ApprovedHomePalette.Accent))
      Text(row.title, color = ApprovedHomePalette.Text, fontSize = 24.sp, lineHeight = 32.sp,
          fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
  }
}
