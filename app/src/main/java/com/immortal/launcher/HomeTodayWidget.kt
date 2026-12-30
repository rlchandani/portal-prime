/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResume
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The glanceable "Today" strip for the left column: a frosted-glass card with three quick rows —
 * next calendar event, weather feels-like + hi/lo, and the moon phase with today's sunrise/sunset.
 * All data is already fetched elsewhere (weather + sun times keyless from Open-Meteo; moon phase is
 * pure date math). Re-reads the clock format on resume so times match the user's 12/24h setting.
 */
@Composable
internal fun TodayStripWidget(modifier: Modifier = Modifier) {
  val context = androidx.compose.ui.platform.LocalContext.current
  var use24 by remember { mutableStateOf(ImmortalSettings.use24HourClock(context)) }
  var fahrenheit by remember { mutableStateOf(ImmortalSettings.useFahrenheit(context)) }
  OnResume {
        use24 = ImmortalSettings.use24HourClock(context)
        fahrenheit = ImmortalSettings.useFahrenheit(context)
  }
  val unit = fahrenheit
  val current = keptHomeWeather<Weather.Current>(unit) {
    readInUnit(unit, { ImmortalSettings.useFahrenheit(context) }, { fahrenheit = it }) { Weather.fetchCurrent(context) }
  }
  // Read once per visit and again when its day is over; a failed read tries again after a minute.
  val forecast = keptHomeWeather<Weather.Forecast>(unit, once = true, leftMs = { it.leftMs() }) {
    readInUnit(unit, { ImmortalSettings.useFahrenheit(context) }, { fahrenheit = it }) { Weather.fetchForecast(context) }
  }
  val clock = rememberWallClockMinute(running = LocalApprovedLauncherPageActive.current)
  // The answer's times are in the UTC offset of the moment it was read: on a clock change night they are read again.
  val utcOffset = rememberByMinute(clock) { java.util.TimeZone.getDefault().getOffset(it) }.value
  val sun = keptHomeWeather<Weather.SunTimes>(unit = utcOffset, once = true, leftMs = { it.leftMs() }) {
    withContext(Dispatchers.IO) { Weather.fetchSunTimes(context) }
  }
  var calendarUrl by remember { mutableStateOf(ScreensaverConfig.load(context).calendarUrl) }
  OnResume { calendarUrl = ScreensaverConfig.load(context).calendarUrl }
  val calendarRefresh = remember { TodayCalendarRefreshGate() }
  val nextCalendarRefresh = remember(calendarUrl, calendarRefresh.revision) { longArrayOf(0L) }
  val calendarRead by produceHomeState(TodayCalendarRead(), calendarUrl, calendarRefresh.revision) {
    val sourceUrl = calendarUrl
    if (sourceUrl.isNullOrBlank()) {
      value = TodayCalendarRead(sourceUrl)
      calendarRefresh.consume(sourceUrl)
      return@produceHomeState
    }
    while (true) {
      val remaining = nextCalendarRefresh[0] - android.os.SystemClock.elapsedRealtime()
      if (remaining > 0) delay(remaining)
      value = (if (value.url == sourceUrl) value else TodayCalendarRead(sourceUrl)).copy(refreshing = true)
      val forceRefresh = calendarRefresh.consume(sourceUrl)
      value = withContext(Dispatchers.IO) {
        TodayCalendarRead.of(sourceUrl,
            CalendarFeed.read(sourceUrl, System.currentTimeMillis(), forceRefresh = forceRefresh))
      }
      nextCalendarRefresh[0] = android.os.SystemClock.elapsedRealtime() + 30L * 60 * 1000
    }
  }
  // From the kept events, without another download: the day turns at midnight, and what is over makes way for the next.
  val calendarState = rememberByMinute(clock, calendarRead, use24) { now -> calendarRead.at(now, use24) }.value
  val currentCalendar = calendarState.forSource(calendarUrl)
  val calendarBusy = currentCalendar.refreshing || calendarRefresh.pending(calendarUrl)



  // Nearest upcoming countdown (birthday/trip) from Settings > Countdown, plus the next alarm and
  // open to-do count. Re-read on resume so newly-added items show. Each is null/absent when empty,
  // so the dashboard rows self-hide rather than showing dead chrome.
  var countdown by remember { mutableStateOf<Pair<String, String>?>(null) }
  var alarmLine by remember { mutableStateOf<Pair<String, String>?>(null) }
  // The household list the widget ticks; collected so a tick here or on another Portal updates the count.
  LaunchedEffect(Unit) { withContext(Dispatchers.IO) { HouseholdListStore.ensureLoaded(context) } }
  val householdList by HouseholdListStore.state.collectAsState()
  val todoRow = remember(householdList) { HomeTodayLines.toDoRow(HomeTodayLines.openToDos(householdList)) }
  // Countdowns and alarms are prefs JSON: read them on IO (both rows start hidden, so the first frame is unchanged).
  var resumes by remember { mutableStateOf(0) }
  OnResume { resumes++ }
  // Also when an alarm is armed for another time, e.g. after its next ring is skipped, and when the day turns ("tomorrow").
  val alarmLedger by AlarmLedgerStore.ledger.collectAsState()
  val refusals by AlarmRefusals.all.collectAsState()
  val day = rememberByMinute(clock) { WallClockDay.of(it) }.value
  LaunchedEffect(resumes, use24, alarmLedger?.armed, refusals, day) {
    val (nextCountdown, nextAlarm) = withContext(Dispatchers.IO) { readTodayLines(context, use24) }
    countdown = nextCountdown
    alarmLine = nextAlarm
  }

  val today = forecast?.days?.firstOrNull()
  val moonName by produceHomeState(initialValue = moonPhase(System.currentTimeMillis()).second) {
    while (true) {
      value = moonPhase(System.currentTimeMillis()).second
      delay(60L * 60 * 1000)
    }
  }
  val sunPair = sun?.formatted(use24)
  val facts = remember(current, sunPair, today, moonName) {
    HomeRefinements.todayFacts(temp = current?.temp, feelsLike = current?.feelsLike, sun = sunPair,
        high = today?.hi, low = today?.lo, moon = moonName)
  }
  // Type, rows and spacing scale with the card (Home UX #2, HomeWidgetScale).
  BoxWithConstraints(modifier) {
    val scale = HomeWidgetScale.of(maxWidth.value, maxHeight.value)
    val metrics = HomeTodayLayout.metrics(scale)
    ImmortalWidgetShell(title = "Today", openPage = "calendar", modifier = Modifier.fillMaxSize()) {
      // Calendar setup is offered by the Calendar widget and this card's Settings action; Today only
      // shows calendar content once one is configured (approved Home v2, change 1).
      if (HomeRefinements.todayShowsCalendar(calendarUrl)) {
        TodayCalendarSection(currentCalendar.copy(refreshing = calendarBusy), onRetry = {
          if (calendarRefresh.request(currentCalendar.copy(refreshing = calendarBusy), calendarUrl)) {
            nextCalendarRefresh[0] = 0L
          }
        }, onAdd = { context.openApprovedHomeSettings("calendar-url") })
        Spacer(Modifier.height(20.dp))
      }
      TodayFactsGrid(facts, metrics, scale)
      alarmLine?.let { (label, whenStr) ->
        Spacer(Modifier.height(metrics.lineGapDp.dp)); TodayRow("⏰", label, whenStr, metrics)
      }
      todoRow?.let { text ->
        Spacer(Modifier.height(metrics.lineGapDp.dp))
        TodayToDoRow(text, metrics) { HouseholdListActivity.open(context) }
      }
      countdown?.let { (label, phrase) ->
        Spacer(Modifier.height(metrics.lineGapDp.dp)); TodayRow("⏳", label, phrase, metrics)
      }
    }
  }
}

/**
 * The Today rows read from prefs JSON: the nearest upcoming countdown and the soonest alarm of every
 * alarm (the main one and the ones Jarvis added). Blocking; call on IO. An unreadable source hides its
 * row and is logged.
 */
private fun readTodayLines(context: android.content.Context, use24: Boolean): Pair<Pair<String, String>?, Pair<String, String>?> {
  val countdown = try {
    CountdownConfig.loadSorted(context).firstOrNull { it.daysUntil() >= 0 }?.let { "${it.emoji} ${it.label}" to it.phrase() }
  } catch (e: Exception) {
    android.util.Log.w(TODAY_TAG, "countdowns unreadable", e)
    null
  }
  val alarm = try {
    val now = System.currentTimeMillis()
    val upcoming = AlarmScheduler.upcoming(context, nowMs = now)
    HomeAlarmSummary.soonest(upcoming)?.let { (cfg, next) ->
      val dated = upcoming.any { it.nextMs == next && it.needsDate(now, java.util.TimeZone.getDefault()) }
      val fmt = SimpleDateFormat((if (dated) "EEE d MMM " else "EEE ") + if (use24) "HH:mm" else "h:mm a", Locale.getDefault())
      HomeAlarmSummary.label(cfg) to fmt.format(java.util.Date(next))
    }
  } catch (e: Exception) {
    android.util.Log.w(TODAY_TAG, "alarms unreadable", e)
    null
  }
  return countdown to alarm
}

private const val TODAY_TAG = "TodayWidget"

/** Today's facts as a two-column grid of small label over value (approved Home v2, change 3). */
@Composable
private fun TodayFactsGrid(facts: List<HomeRefinements.TodayFact>, metrics: HomeTodayLayout.Metrics, scale: Float) {
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val column = (maxWidth.value - metrics.columnGapDp) / 2
    Column(verticalArrangement = Arrangement.spacedBy(metrics.rowGapDp.dp)) {
      facts.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(metrics.columnGapDp.dp)) {
          row.forEach { fact ->
            val valueSp = HomeTodayLayout.valueSp(fact.value, scale, column)
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
              Text(fact.label, color = ApprovedHomePalette.Secondary, fontSize = metrics.labelSp.sp,
                  lineHeight = (metrics.labelSp * HomeTodayLayout.LINE).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
              // Two lines so long values ("Waning crescent", localized times) wrap instead of clipping.
              Text(fact.value, color = ApprovedHomePalette.Text, fontSize = valueSp.sp,
                  lineHeight = (valueSp * HomeTodayLayout.LINE).sp, fontWeight = FontWeight.SemiBold,
                  maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
          }
          if (row.size == 1) Spacer(Modifier.weight(1f))
        }
      }
    }
  }
}

/** The open to-dos as one full-width tappable row: "✓ 1 to-do … Open list ›" opens the household list. */
@Composable
private fun TodayToDoRow(text: String, metrics: HomeTodayLayout.Metrics, onOpen: () -> Unit) {
  val shape = RoundedCornerShape(metrics.todoRadiusDp.dp)
  Row(Modifier.fillMaxWidth().height(metrics.todoHeightDp.dp).clip(shape).background(ApprovedHomePalette.Chrome)
      .semantics(mergeDescendants = true) { contentDescription = "$text, open the household list" }
      .tvFocusable(shape, focusScale = 1f, ringColor = ApprovedHomePalette.Accent, onClick = onOpen)
      .padding(horizontal = (metrics.todoHeightDp * 0.34f).dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy((metrics.todoHeightDp * 0.17f).dp)) {
    Text("✓", color = ApprovedHomePalette.Text, fontSize = metrics.todoTextSp.sp, fontWeight = FontWeight.SemiBold)
    Text(text, color = ApprovedHomePalette.Text, fontSize = metrics.todoTextSp.sp,
        lineHeight = (metrics.todoTextSp * HomeTodayLayout.LINE).sp, fontWeight = FontWeight.Medium,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    Text("Open list ›", color = ApprovedHomePalette.Secondary, fontSize = metrics.todoTrailingSp.sp, maxLines = 1)
  }
}

@Composable
private fun TodayRow(glyph: String, text: String, trailing: String?, metrics: HomeTodayLayout.Metrics) {
  val lineHeight = (metrics.rowTextSp * HomeTodayLayout.LINE).sp
  Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy((metrics.rowTextSp * 0.5f).dp),
  ) {
    Text(glyph, color = ApprovedHomePalette.Text, fontSize = metrics.rowTextSp.sp, lineHeight = lineHeight,
        modifier = Modifier.width((metrics.rowTextSp * 1.25f).dp), textAlign = TextAlign.Center)
    Text(
        text,
        color = ApprovedHomePalette.Text,
        fontSize = metrics.rowTextSp.sp,
        lineHeight = lineHeight,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
    )
    if (trailing != null) {
      Text(trailing, color = ApprovedHomePalette.Secondary, fontSize = metrics.todoTrailingSp.sp,
          lineHeight = (metrics.todoTrailingSp * HomeTodayLayout.LINE).sp,
          maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = (160 * metrics.rowTextSp / 24f).dp))
    }
  }
}

/**
 * Moon phase (glyph + name) from the epoch, via the standard synodic-month approximation
 * (29.53059 days from a known new moon). Pure date math — no network, good to ~1 day.
 */
private fun moonPhase(nowMillis: Long): Pair<String, String> {
  val synodic = 29.530588853
  val knownNew = 947182440000L // 2000-01-06 18:14 UTC, a reference new moon
  val days = (nowMillis - knownNew).toDouble() / 86_400_000.0
  val age = ((days % synodic) + synodic) % synodic
  return when {
    age < 1.84 -> "🌑" to "New moon"
    age < 5.53 -> "🌒" to "Waxing crescent"
    age < 9.22 -> "🌓" to "First quarter"
    age < 12.91 -> "🌔" to "Waxing gibbous"
    age < 16.61 -> "🌕" to "Full moon"
    age < 20.30 -> "🌖" to "Waning gibbous"
    age < 23.99 -> "🌗" to "Last quarter"
    age < 27.68 -> "🌘" to "Waning crescent"
    else -> "🌑" to "New moon"
  }
}
