/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.delay

/** One month to pick a reminder's day from. Days are [ReminderDue.dayOf] numbers. Pure. */
internal object ReminderMonth {
  /** No month needs more; always this many, so the arrows stay where they are. */
  const val ROWS = 6
  private const val WEEK = 7
  private const val YEARS = 2L

  /** [open]: may be picked. Earlier days and those after [lastDay] may not. */
  data class Cell(val day: Long, val number: String, val open: Boolean, val today: Boolean, val chosen: Boolean, val spoken: String)

  /** [weeks]: null where the month has no day. */
  data class Page(val title: String, val weekdays: List<String>, val weeks: List<List<Cell?>>, val earlier: Boolean, val later: Boolean)

  /** Two years on: the store takes no due time after that ([ReminderLimits.MAX_DUE_AHEAD_MS]). */
  fun lastDay(today: Long): Long = LocalDate.ofEpochDay(today).plusYears(YEARS).toEpochDay()

  fun mayPick(day: Long, today: Long): Boolean = day in today..lastDay(today)

  /** The month to begin with: the chosen day's, or this one when that can't be picked (any more). */
  fun first(chosen: Long?, today: Long): YearMonth =
      YearMonth.from(LocalDate.ofEpochDay(chosen?.takeIf { mayPick(it, today) } ?: today))

  /** Weeks begin as the calendar's do, by the region's own first weekday. */
  fun of(month: YearMonth, chosen: Long?, today: Long, locale: Locale = Locale.getDefault()): Page {
    val weekStart = WeekFields.of(locale).firstDayOfWeek
    val first = month.atDay(1)
    val blank = Math.floorMod(first.dayOfWeek.value - weekStart.value, WEEK)
    val name = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", locale)
    val cells = List(ROWS * WEEK) { index ->
      val number = index - blank + 1
      if (number !in 1..month.lengthOfMonth()) null else {
        val date = month.atDay(number)
        val day = date.toEpochDay()
        Cell(day, number.toString(), mayPick(day, today), day == today, day == chosen,
            (if (day == today) "Today, " else "") + name.format(date))
      }
    }
    val shortDay = DateTimeFormatter.ofPattern("EEE", locale)
    val weekdays = List(WEEK) { shortDay.format(first.plusDays((it - blank).toLong())) }
    return Page(DateTimeFormatter.ofPattern("MMMM yyyy", locale).format(first), weekdays, cells.chunked(WEEK),
        earlier = month > YearMonth.from(LocalDate.ofEpochDay(today)),
        later = month < YearMonth.from(LocalDate.ofEpochDay(lastDay(today))))
  }
}

private fun reminderToday(): Long = ReminderDue.dayOf(ReminderStore.clock(), TimeZone.getDefault())

/**
 * Over the reminder sheet, whose form stays as it is under it. A day goes back with it; [onDismiss] goes back without.
 * [onPick] also gets the day it is by then, which may be another one than when the sheet opened.
 */
@Composable
internal fun ReminderDayPage(chosen: Long?, onDismiss: () -> Unit, onPick: (day: Long, today: Long) -> Unit) {
  val today by produceState(reminderToday()) {
    while (true) {
      delay(TODAY_CHECK_MS)
      value = reminderToday()
    }
  }
  var month by remember { mutableStateOf(ReminderMonth.first(chosen, reminderToday())) }
  val page = remember(month, chosen, today) { ReminderMonth.of(month, chosen, today) }
  // The month and the arrows are in the fixed parts: on the turned Mini the days scroll between them.
  ToolsSheet(page.title, onDismiss, actions = {
    ToolsButton("‹", enabled = page.earlier, modifier = Modifier.semantics { contentDescription = "Previous month" }) {
      month = month.minusMonths(1)
    }
    ToolsButton("›", enabled = page.later, modifier = Modifier.semantics { contentDescription = "Next month" }) {
      month = month.plusMonths(1)
    }
    ToolsButton("Cancel", onClick = onDismiss)
  }) {
    val cellHeight = if (currentLayoutClass().compactLandscape) 48.dp else 64.dp
    Column(Modifier.fillMaxWidth()) {
      // Each day says its own weekday, so the headings would only be read twice.
      Row(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
        page.weekdays.forEach {
          Text(it, color = LocalApprovedPalette.current.secondary, fontSize = 18.sp, lineHeight = 24.sp,
              textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Clip, modifier = Modifier.weight(1f))
        }
      }
      page.weeks.forEach { week ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          week.forEach { cell ->
            if (cell == null) Box(Modifier.weight(1f).heightIn(min = cellHeight))
            else ReminderDayCell(cell, Modifier.weight(1f).heightIn(min = cellHeight)) { onPick(cell.day, reminderToday()) }
          }
        }
      }
    }
  }
}

@Composable
private fun ReminderDayCell(cell: ReminderMonth.Cell, modifier: Modifier, onClick: () -> Unit) {
  val p = LocalApprovedPalette.current
  val shape = RoundedCornerShape(16.dp)
  Box(modifier.clip(shape).background(if (cell.chosen && cell.open) p.accent else Color.Transparent)
      .then(if (cell.today) Modifier.border(2.dp, p.accent, shape) else Modifier)
      .tvFocusable(shape, focusScale = 1f, ringColor = if (cell.chosen) p.text else p.accent, enabled = cell.open, onClick = onClick)
      .semantics { contentDescription = cell.spoken; selected = cell.chosen },
      contentAlignment = Alignment.Center) {
    Text(cell.number, fontSize = 24.sp, lineHeight = 32.sp, textAlign = TextAlign.Center,
        fontWeight = if (cell.today || cell.chosen) FontWeight.SemiBold else FontWeight.Normal,
        color = when {
          !cell.open -> p.secondary.copy(alpha = .5f)
          cell.chosen -> p.accentInk
          else -> p.text
        }, modifier = Modifier.clearAndSetSemantics { })
  }
}

/** How often an open page looks whether midnight has passed. */
private const val TODAY_CHECK_MS = 30_000L
