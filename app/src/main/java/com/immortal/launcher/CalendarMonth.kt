/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.TimeZone

/** "Month" in the sheet behind Home's Calendar card: five weeks from this one on, and one day of them in full. Pure. */
internal object CalendarMonth {
  /** Waits for the owner's look decision; until then the sheet is the week alone. */
  const val OFFERED = false

  /** The feed holds 45 days from now, so these five weeks always lie inside it. */
  const val ROWS = 5
  const val MAX_DOTS = 3
  private const val WEEK = 7

  /** [past]: before today. What was on then isn't kept, so such a day says nothing about its events. */
  data class Cell(val date: LocalDate, val label: String, val past: Boolean, val today: Boolean, val events: Int,
      val spoken: String) {
    val dots: Int get() = minOf(events, MAX_DOTS)
  }

  data class Grid(val weekdays: List<String>, val weeks: List<List<Cell>>)

  /** One day with the week's own rows. [more]: events beyond [CalendarWeek.MAX_EVENTS]. */
  data class Day(val date: LocalDate, val today: Boolean, val label: String, val entries: List<CalendarWeek.Entry>, val more: Int)

  /** An event of several days counts on each of them; one that is over, on none. */
  fun of(
      events: List<CalendarFeed.Event>,
      nowMillis: Long,
      timeZone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault(),
  ): Grid {
    val zone = timeZone.toZoneId()
    val today = dateOf(nowMillis, zone)
    val first = firstDay(today, locale)
    val counts = IntArray(ROWS * WEEK)
    for (event in events) {
      if (!event.allDay && !HomePresentationCalendar.isUpcoming(event, nowMillis)) continue
      val from = ChronoUnit.DAYS.between(first, dateOf(event.startMillis, zone)).coerceAtLeast(ChronoUnit.DAYS.between(first, today))
      val to = ChronoUnit.DAYS.between(first, lastDate(event, zone)).coerceAtMost(counts.size - 1L)
      for (day in from..to) counts[day.toInt()]++
    }
    val shortDay = DateTimeFormatter.ofPattern("EEE", locale)
    val monthStart = DateTimeFormatter.ofPattern("MMM d", locale)
    val fullDay = fullDay(locale)
    val cells = counts.indices.map { index ->
      val date = first.plusDays(index.toLong())
      val label = if (index == 0 || date.dayOfMonth == 1) monthStart.format(date) else date.dayOfMonth.toString()
      Cell(date, label, date < today, date == today, counts[index], spoken(fullDay.format(date), date, today, counts[index]))
    }
    return Grid(cells.take(WEEK).map { shortDay.format(it.date) }, cells.chunked(WEEK))
  }

  /** The day under the grid: [picked], or today when nothing is picked or that day is over by now. */
  fun day(
      events: List<CalendarFeed.Event>,
      picked: LocalDate?,
      nowMillis: Long,
      use24: Boolean,
      timeZone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault(),
  ): Day {
    val zone = timeZone.toZoneId()
    val today = dateOf(nowMillis, zone)
    val date = picked?.takeIf { it > today && it <= lastDay(today, locale) } ?: today
    val end = startOf(date.plusDays(1), zone)
    // The coming week as it will be at that day's first moment, without the days after it.
    val week = CalendarWeek.of(events.filter { it.startMillis < end }, if (date == today) nowMillis else startOf(date, zone),
        use24, timeZone, locale)
    val label = fullDay(locale).format(date)
    return Day(date, date == today, if (date == today) "Today, $label" else label, week.days.flatMap { it.entries }, week.more)
  }

  private fun spoken(name: String, date: LocalDate, today: LocalDate, events: Int): String = when {
    date < today -> "$name, past"
    else -> (if (date == today) "Today, $name" else name) + when (events) {
      0 -> if (date == today) ", no more events" else ", no events"
      1 -> ", 1 event"
      else -> ", $events events"
    }
  }

  private fun fullDay(locale: Locale): DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, MMMM d", locale)

  /** The first day of [today]'s week, by the region's own first weekday. */
  private fun firstDay(today: LocalDate, locale: Locale): LocalDate =
      today.with(TemporalAdjusters.previousOrSame(WeekFields.of(locale).firstDayOfWeek))

  private fun lastDay(today: LocalDate, locale: Locale): LocalDate = firstDay(today, locale).plusDays(ROWS * WEEK - 1L)

  private fun startOf(date: LocalDate, zone: ZoneId): Long = date.atStartOfDay(zone).toInstant().toEpochMilli()

  private fun dateOf(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

  /** By date, as [CalendarWeek] does: an all-day end can be 1 AM; a timed event ending at midnight isn't on the next day. */
  private fun lastDate(event: CalendarFeed.Event, zone: ZoneId): LocalDate {
    val first = dateOf(event.startMillis, zone)
    val last = if (event.allDay) dateOf(event.endMillis, zone).minusDays(1) else dateOf(event.endMillis - 1, zone)
    return if (last < first) first else last
  }
}

/** The five weeks and the chosen day under them. [events] are the sheet's own and can become empty at any time. */
@Composable
internal fun CalendarMonthView(events: List<CalendarFeed.Event>, now: Long, use24: Boolean) {
  var picked by remember { mutableStateOf<LocalDate?>(null) }
  val grid = remember(events, now) { CalendarMonth.of(events, now) }
  val day = remember(events, picked, now, use24) { CalendarMonth.day(events, picked, now, use24) }
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    // Each day says its own weekday, so the headings would only be read twice.
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
      grid.weekdays.forEach {
        Text(it, color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp, textAlign = TextAlign.Center,
            maxLines = 1, overflow = TextOverflow.Clip, modifier = Modifier.weight(1f))
      }
    }
    grid.weeks.forEach { week ->
      Row(Modifier.fillMaxWidth()) {
        week.forEach { cell -> CalendarMonthCell(cell, cell.date == day.date, Modifier.weight(1f)) { picked = cell.date } }
      }
    }
  }
  CalendarMonthDay(day, picked)
}

@Composable
private fun CalendarMonthCell(cell: CalendarMonth.Cell, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val shape = RoundedCornerShape(16.dp)
  val use = if (cell.past) Modifier.alpha(PAST_ALPHA).clearAndSetSemantics { contentDescription = cell.spoken }
      else Modifier.background(if (chosen) ApprovedHomePalette.Chrome else Color.Transparent)
          .tvFocusable(shape, focusScale = 1f, ringColor = ApprovedHomePalette.Accent, role = null, onClick = onClick)
          .semantics { role = Role.Tab; selected = chosen; contentDescription = cell.spoken }
  Column(modifier.heightIn(min = 64.dp).clip(shape).then(use).padding(vertical = 6.dp),
      horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val number = if (cell.today) Modifier.background(ApprovedHomePalette.Accent, RoundedCornerShape(18.dp)).padding(horizontal = 10.dp)
        else Modifier
    Text(cell.label, textAlign = TextAlign.Center, fontSize = 22.sp, lineHeight = 30.sp,
        color = when {
          cell.today -> LocalApprovedPalette.current.accentInk
          cell.past -> ApprovedHomePalette.Secondary
          else -> ApprovedHomePalette.Text
        },
        fontWeight = if (cell.today) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier.clearAndSetSemantics { }.then(number))
    // Its height stays without dots, so all numbers of a row are level.
    Row(Modifier.height(DOT), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      repeat(cell.dots) { Box(Modifier.size(DOT).background(ApprovedHomePalette.Accent, CircleShape)) }
    }
  }
}

@Composable
private fun CalendarMonthDay(day: CalendarMonth.Day, picked: LocalDate?) {
  val requester = remember { BringIntoViewRequester() }
  val peek = with(LocalDensity.current) { DAY_PEEK.toPx() }
  // On a low screen the list starts below the edge: without this a tap would seem to do nothing.
  LaunchedEffect(picked) { if (picked != null) requester.bringIntoView(Rect(0f, 0f, 1f, peek)) }
  Column(Modifier.fillMaxWidth().bringIntoViewRequester(requester), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(day.label, color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp,
        fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
    if (day.entries.isEmpty()) {
      ApprovedHomeWidgetMessage(if (day.today) "No more events today" else "No events on this day")
    }
    day.entries.forEach { CalendarWeekRow(it) }
    if (day.more > 0) ApprovedHomeWidgetMessage("And ${day.more} more")
  }
}

private const val PAST_ALPHA = .5f
private val DOT = 6.dp
/** The chosen day's heading and its first event. */
private val DAY_PEEK = 150.dp
