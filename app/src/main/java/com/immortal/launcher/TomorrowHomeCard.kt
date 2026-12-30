/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResume
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The "Tomorrow" card beside the Home greeting, 18:00–23:00 while it is switched on and until hidden for the evening. A
 * tap opens its sheet, which may stay open after 23:00 but not past midnight, when its "tomorrow" is over.
 */
@Composable
internal fun TomorrowHomeCard(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  // Followed live: it can be switched from the phone while Home is open.
  val saved by rememberPreferenceSnapshot(TomorrowCardConfig.PREFS) {
    TomorrowCardConfig.load(it).enabled to TomorrowCardConfig.hiddenDay(it)
  }
  val (enabled, hiddenDay) = saved
  if (!enabled) return
  var resumes by remember { mutableIntStateOf(0) }
  OnResume { resumes++ }
  val home by WhosThere.homeView.collectAsState()
  val guests = rememberGuestHides(GuestContent.CALENDAR)
  // The system minute tick, not a delay loop: see [BriefingHomeCard].
  val minute by rememberWallClockMinute()
  val now = remember(minute, resumes) { System.currentTimeMillis() }
  val zone = TimeZone.getDefault()
  TomorrowPlace(Tomorrow.allowed(enabled, home, guests), now, zone, hiddenDay,
      card = { onOpen ->
        HomeGreetingCard(
            title = "Tomorrow",
            subtitle = "See what’s ahead",
            openLabel = "Open tomorrow’s events, weather and first alarm",
            hideLabel = "Hide Tomorrow for this evening",
            onOpen = onOpen,
            onHide = {
              TomorrowCardConfig.hideFor(context, BriefingPolicy.localDay(System.currentTimeMillis(), TimeZone.getDefault()))
            },
            modifier = modifier) {
          ApprovedHomeIcon("moon", Modifier.size(40.dp), ApprovedHomePalette.Accent)
        }
      },
      sheet = { day, onDismiss -> TomorrowSheet(day, zone, resumes, onDismiss) })
}

/** Which of the [card] and its [sheet] is there. The sheet closes for good when Home leaves the screen. */
@Composable
internal fun TomorrowPlace(
    allowed: Boolean,
    now: Long,
    zone: TimeZone,
    hiddenDay: Long?,
    card: @Composable (onOpen: () -> Unit) -> Unit,
    sheet: @Composable (day: TomorrowDay, onDismiss: () -> Unit) -> Unit,
) {
  val day = TomorrowDay.of(now, zone)
  // The dialog itself is only drawn on a page in front; without this it would be back with the page.
  val inFront = LocalApprovedLauncherPageActive.current && LocalApprovedWidgetPageInput.current
  // The day the sheet was opened for: another day, or another time zone, closes it.
  var opened by remember { mutableStateOf<TomorrowDay?>(null) }
  val open = allowed && inFront && opened == day
  // Closed by midnight, guests, a personal Home or another tab, it must not come back by itself later.
  LaunchedEffect(open) { if (!open) opened = null }
  if (allowed && Tomorrow.cardVisible(now, zone, hiddenDay)) card { opened = day }
  if (open) sheet(day) { opened = null }
}

/** What has been read so far; null is still loading. The forecast is wrapped because "no forecast" is an answer too. */
internal data class TomorrowFacts(
    val events: Tomorrow.Events? = null,
    val weather: TomorrowForecast? = null,
    val alarm: String? = null,
)

internal data class TomorrowForecast(val day: Tomorrow.DayWeather?)

/** How the sheet reads its parts; each leaves the main thread by itself. [wait] is the pause between two reads. */
internal class TomorrowReads(
    val events: suspend () -> Tomorrow.Events,
    /** Null is a failure; a forecast without tomorrow is an answer. */
    val weather: suspend () -> TomorrowForecast?,
    val alarm: suspend () -> String,
    val wait: suspend (Long) -> Unit = { delay(it) },
)

private class TomorrowRead<out T>(val shown: T, val failed: Boolean)

/**
 * Each part appears when it has been read, so a slow forecast doesn't hold up the alarm. All are read again after
 * [resumes] and every ten minutes, calendar and weather sooner after a failed read ([keepHomeCalendar]); what was there
 * stays up meanwhile. The alarm is read again too when another time is [armed]: it can be changed or skipped by voice or
 * from the phone.
 */
@Composable
internal fun rememberTomorrowFacts(day: TomorrowDay, resumes: Int, armed: Any?, reads: TomorrowReads): TomorrowFacts {
  val events = rememberTomorrowRead<Tomorrow.Events>(day, resumes, reads.wait) { shown ->
    val read = reads.events()
    TomorrowRead(Tomorrow.refreshed(shown, read), read.failed)
  }
  val weather = rememberTomorrowRead<TomorrowForecast>(day, resumes, reads.wait) { shown ->
    val read = reads.weather()
    TomorrowRead(TomorrowForecast(read?.day ?: shown?.day), failed = read == null)
  }
  var alarm by remember(day) { mutableStateOf<String?>(null) }
  LaunchedEffect(day, resumes, armed) {
    while (true) {
      alarm = reads.alarm()
      reads.wait(TOMORROW_REFRESH_MS)
    }
  }
  return TomorrowFacts(events, weather, alarm)
}

/** What [read] last gave to show, null before the first answer. [read] is told what is shown now. */
@Composable
private fun <T : Any> rememberTomorrowRead(day: TomorrowDay, resumes: Int, wait: suspend (Long) -> Unit,
                                           read: suspend (shown: T?) -> TomorrowRead<T>): T? {
  val last = remember(day) { mutableStateOf<TomorrowRead<T>?>(null) }
  LaunchedEffect(day, resumes) {
    last.keepHomeCalendar(HomeCalendarPace(), nowMs = { SystemClock.elapsedRealtime() },
        failed = { it?.failed == true }, reading = { it }, wait = wait, refreshMs = TOMORROW_REFRESH_MS) {
      read(last.value?.shown)
    }
  }
  return last.value?.shown
}

@Composable
private fun TomorrowSheet(day: TomorrowDay, zone: TimeZone, resumes: Int, onDismiss: () -> Unit) {
  val context = LocalContext.current.applicationContext
  val ledger by AlarmLedgerStore.ledger.collectAsState()
  val reads = remember(context, day, zone) {
    TomorrowReads(
        events = { withContext(Dispatchers.IO) { TomorrowLoader.events(context, day, zone) } },
        weather = { withContext(Dispatchers.IO) { TomorrowLoader.weather(context, day) } },
        alarm = { withContext(Dispatchers.IO) { TomorrowLoader.alarm(context, day, zone) } })
  }
  val facts = rememberTomorrowFacts(day, resumes, ledger?.armed, reads)
  ApprovedHomeDialog("Tomorrow", onDismiss) {
    ApprovedHomeWidgetMessage(BriefingCopy.dayLine(day.startMs, zone, Locale.getDefault()))
    TomorrowPart("Calendar") { TomorrowEvents(facts.events) }
    TomorrowPart("Weather") { TomorrowWeather(facts.weather) }
    TomorrowPart("First alarm") { TomorrowLine(facts.alarm ?: "Checking the alarms…", muted = facts.alarm == null) }
  }
}

@Composable
private fun TomorrowPart(title: String, content: @Composable ColumnScope.() -> Unit) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(title, color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp,
        fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
    content()
  }
}

@Composable
private fun TomorrowEvents(events: Tomorrow.Events?) {
  if (events == null) return TomorrowLine("Loading calendar…", muted = true)
  events.note?.let { TomorrowLine(it, muted = true) }
  events.entries.forEach { CalendarWeekRow(it) }
  if (events.more > 0) TomorrowLine("And ${events.more} more", muted = true)
}

@Composable
private fun TomorrowWeather(weather: TomorrowForecast?) {
  if (weather == null) return TomorrowLine("Checking the weather…", muted = true)
  val day = weather.day ?: return TomorrowLine("Weather isn’t available right now", muted = true)
  Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = day.spoken }.remoteScrollStop().padding(8.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
    Text(day.emoji, fontSize = 32.sp, lineHeight = 42.sp)
    // Under each other, so a narrow column or large text wraps instead of squeezing.
    Column(Modifier.weight(1f)) {
      Text(day.range, color = ApprovedHomePalette.Text, fontSize = 24.sp, lineHeight = 32.sp)
      if (day.rain != null) Text(day.rain, color = ApprovedHomePalette.Secondary, fontSize = 20.sp, lineHeight = 28.sp)
    }
  }
}

@Composable
private fun TomorrowLine(text: String, muted: Boolean) {
  Text(text, color = if (muted) ApprovedHomePalette.Secondary else ApprovedHomePalette.Text, fontSize = 24.sp,
      lineHeight = 32.sp, modifier = Modifier.fillMaxWidth().remoteScrollStop().padding(8.dp))
}

private const val TOMORROW_REFRESH_MS = 10 * 60_000L
