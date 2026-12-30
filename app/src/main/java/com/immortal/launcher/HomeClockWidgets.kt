/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResume
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ImmortalWorldClockWidget(modifier: Modifier = Modifier) {
  val context = androidx.compose.ui.platform.LocalContext.current
  var clocks by remember { mutableStateOf(WorldClocks.load(context)) }
  var use24 by remember { mutableStateOf(ImmortalSettings.use24HourClock(context)) }
  OnResume {
        clocks = WorldClocks.load(context)
        use24 = ImmortalSettings.use24HourClock(context)
  }
  val now by produceHomeState(initialValue = Date()) {
    while (true) {
      value = Date()
      delay(60_000L - System.currentTimeMillis() % 60_000L)
    }
  }
  val selected = remember(clocks) { clocks.take(WorldClocks.ON_WIDGET) }
  val times = rememberZoneTimes(remember(selected) { selected.map { it.zone } })
  ImmortalWidgetShell(title = "World clock", openPage = "world", modifier = modifier,
      scrollContent = false) {
    if (selected.isEmpty()) {
      ApprovedHomeWidgetMessage("Add cities to see their local time.")
    } else if (times != null) BoxWithConstraints(Modifier.fillMaxSize()) {
      val density = androidx.compose.ui.platform.LocalDensity.current
      val availableHeight = maxHeight
      val availableWidth = maxWidth
      val fontScale = androidx.compose.ui.platform.LocalConfiguration.current.fontScale
      // Portal firmware's SP conversion can under-budget enlarged text. Keep the
      // configured scale explicit and reserve at least its linear line height.
      val rowHeight = maxOf(with(density) { 52.sp.toDp().value }, 52f * fontScale) +
          maxOf(with(density) { 26.sp.toDp().value }, 26f * fontScale) + 2f
      val footerHeight = maxOf(with(density) { 24.sp.toDp().value }, 24f * fontScale)
      val visibleCount = remember(clocks.size, availableHeight, rowHeight, footerHeight) {
        homeWorldClockVisibleCount(clocks.size, availableHeight.value,
            rowHeight, footerHeight)
      }
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        selected.take(visibleCount).forEach { clock ->
          val display = remember(clock, now, use24, times) {
            worldClockLine(now, times.at(clock.zone, now), use24, clock.label, Locale.getDefault())
          }
          Column {
            Text(display.first, color = ApprovedHomePalette.Text, fontSize = 48.sp, lineHeight = 52.sp,
                fontWeight = FontWeight.Normal, letterSpacing = (-1).sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            WorldClockCaption(display.second, clock.label, availableWidth)
          }
        }
        val remaining = clocks.size - visibleCount
        if (remaining > 0 && availableHeight.value >= footerHeight) {
          Text(if (visibleCount == 0) "$remaining ${if (remaining == 1) "city" else "cities"}"
              else "$remaining more ${if (remaining == 1) "city" else "cities"}",
              color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp,
              maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
    }
  }

}

/** "City · Weekday" under a time. A long name loses the weekday, then shrinks; it is never cut. */
@Composable
private fun WorldClockCaption(caption: String, name: String, available: Dp) {
  val measurer = rememberTextMeasurer()
  val style = LocalTextStyle.current.merge(TextStyle(fontSize = 20.sp, lineHeight = 26.sp))
  val width = with(LocalDensity.current) { available.toPx() }
  val (text, scale) = remember(caption, name, width, measurer, style) {
    fun measured(text: String) = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width.toFloat()
    val full = measured(caption)
    if (worldClockCaptionShowsDay(width, full)) caption to worldClockNameFit(width, full).scale
    else name to worldClockNameFit(width, measured(name)).scale
  }
  Text(text, color = ApprovedHomePalette.Secondary, fontSize = 20.sp * scale, lineHeight = 26.sp, maxLines = 1,
      overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
}

/** Shown for a saved zone that has no rules. */
internal const val NO_TIME = "--:--"

/**
 * The two lines of one world-clock row: the local time and "City · Weekday", each formatted with the zone's OWN
 * formatters. Pure (no shared-formatter mutation, the latent smell it replaces), so it is unit-tested against
 * reference [SimpleDateFormat]s. Built per visible zone only when the minute (or 12/24h) changes, so allocation is
 * off the per-frame path. [tz] comes from [ZoneTimes.at]; null (an unknown zone) shows no time instead of GMT's.
 */
internal fun worldClockLine(now: Date, tz: TimeZone?, use24: Boolean, city: String, locale: Locale): Pair<String, String> {
  if (tz == null) return NO_TIME to city
  val time = SimpleDateFormat(if (use24) "HH:mm" else "h:mm a", locale).apply { timeZone = tz }
  val weekday = SimpleDateFormat("EEEE", locale).apply { timeZone = tz }
  return time.format(now) to "$city · ${weekday.format(now)}"
}


/** Saves the main alarm's switch and re-arms alarms on IO; a failed save says so and shows what is saved. */
private suspend fun toggleMainAlarm(context: Context, on: Boolean): ShownAlarm =
    try {
      val (now, note) = withContext(Dispatchers.IO) { ToolsAlarmEdits.turn(context.applicationContext, on) }
      if (note != null) Toast.makeText(context, note, Toast.LENGTH_LONG).show()
      now
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("ImmortalAlarmWidget", "couldn't save the alarm switch", e)
      Toast.makeText(context, "Couldn’t save the alarm. Try again.", Toast.LENGTH_SHORT).show()
      withContext(Dispatchers.IO) { ShownAlarm.of(context) }
    }

/**
 * Home widget for the alarms. Shows the soonest armed alarm (the main one or one Jarvis added, the same
 * pick as Today) with its label and time left, or "No alarm set"; the switch turns the main alarm
 * ([AlarmConfig]) on/off, and tapping the body opens the alarm editor. Follows edits while visible.
 */
@Composable
internal fun ImmortalAlarmWidget(modifier: Modifier = Modifier) {
  val context = androidx.compose.ui.platform.LocalContext.current
  var mainAlarm by remember { mutableStateOf(ShownAlarm.of(context)) }
  val cfg = mainAlarm.config
  var more by remember { mutableStateOf(MoreAlarms.loadForScreen(context)) }
  var use24 by remember { mutableStateOf(ImmortalSettings.use24HourClock(context)) }
  OnResume {
    mainAlarm = ShownAlarm.of(context)
    more = MoreAlarms.loadForScreen(context)
    use24 = ImmortalSettings.use24HourClock(context)
  }
  val active = LocalApprovedLauncherPageActive.current
  DisposableEffect(context, active) {
    val stopMain = if (active) AlarmConfig.observeSnapshot(context) { mainAlarm = ShownAlarm.of(context) } else null
    val stopMore = if (active) MoreAlarms.observe(context) { more = MoreAlarms.loadForScreen(context) } else null
    if (active) {
      mainAlarm = ShownAlarm.of(context)
      more = MoreAlarms.loadForScreen(context)
    }
    onDispose { stopMain?.invoke(); stopMore?.invoke() }
  }
  val anyArmed = cfg.enabled || more.any { it.config.enabled }
  val minuteTick by produceHomeState(initialValue = 0L, anyArmed) {
    if (!anyArmed) return@produceHomeState
    while (true) {
      val now = System.currentTimeMillis()
      value = now
      delay(homeAlarmWidgetRefreshDelayMs(now))
    }
  }
  val facts by rememberAlarmFacts(active)
  // The tick invalidates the caption; use current wall time on edits and visibility changes too.
  val shown = remember(cfg, more, minuteTick, active, facts) {
    val now = System.currentTimeMillis()
    HomeAlarmSummary.shown(AlarmWords.upcoming(listOf(MoreAlarms.Alarm(MoreAlarms.MAIN_ID, cfg)) + more, facts, now), now)
  }
  val armed = shown.remainingMinutes != null
  val scope = rememberCoroutineScope()
  val open: () -> Unit = { context.openApprovedHomeSettings("alarm") }
  // Preserve the editable alarm time and inline enabled control within the approved card.
  ImmortalWidgetShell(title = "Alarm", openPage = "alarm", modifier = modifier.tvFocusableRow { open() }) {
    val is12 = !use24
    val time = shown.config
    val h12 = if (time.hour % 12 == 0) 12 else time.hour % 12
    Row(verticalAlignment = Alignment.Bottom) {
      Text(
          if (is12) "%d:%02d".format(h12, time.minute) else "%02d:%02d".format(time.hour, time.minute),
          color = if (armed) ApprovedHomePalette.Text else ApprovedHomePalette.Secondary,
          fontSize = 48.sp,
          // Was 100sp — a ~2x line box that dropped the bottom-aligned AM/PM off the baseline and
          // opened a dead gap above the caption. Match the size+~4 convention used by the other times.
          lineHeight = 52.sp,
          fontWeight = FontWeight.Normal,
          letterSpacing = (-1).sp,
      )
      if (is12) {
        Text(
            if (time.hour < 12) " AM" else " PM",
            color = ApprovedHomePalette.Secondary,
            fontSize = 22.sp,
            lineHeight = 30.sp,
            fontWeight = FontWeight.Normal,
            modifier = Modifier.padding(bottom = 5.dp),
        )
      }
    }
    Text(
        facts?.let { AlarmWords.snoozed(it) ?: AlarmWords.wontRing(it) }
            ?: if (mainAlarm.unread) ShownAlarm.UNREAD_SHORT else HomeAlarmSummary.caption(shown),
        color = ApprovedHomePalette.Secondary,
        fontSize = 22.sp,
        lineHeight = 30.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 12.dp),
    )
    Spacer(Modifier.height(20.dp))
    Box(
        modifier = Modifier
            .size(width = 64.dp, height = 38.dp)
            .clip(RoundedCornerShape(19.dp))
            .background(if (cfg.enabled) ApprovedHomePalette.Accent else ApprovedHomePalette.Chrome)
            .semantics { contentDescription = "Alarm" }
            .toggleable(value = cfg.enabled, role = Role.Switch) {
              val on = !cfg.enabled
              mainAlarm = ShownAlarm(cfg.copy(enabled = on), unread = false)
              // Saving re-arms every alarm through AlarmManager: off the main thread, as Tools does.
              scope.launch { mainAlarm = toggleMainAlarm(context, on) }
            },
    ) {
      Box(
          Modifier
              .align(if (cfg.enabled) Alignment.CenterEnd else Alignment.CenterStart)
              .padding(horizontal = 4.dp)
              .size(30.dp)
              .clip(CircleShape)
              .background(ApprovedHomePalette.Text))
    }
  }
}
