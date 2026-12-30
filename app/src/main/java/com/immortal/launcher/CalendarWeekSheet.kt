/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.delay

/** What "The coming week" lists, from the events Home's Calendar card already holds. Pure. */
internal object CalendarWeek {
  const val DAYS = 7

  /** The sheet draws all its rows at once, so a feed gone wild must not fill it. */
  const val MAX_EVENTS = 100

  data class Entry(val title: String, val time: String, val place: String?, val spoken: String)

  data class Day(val label: String, val entries: List<Entry>)

  /** Days without events are left out. [more]: events of this week beyond [MAX_EVENTS]. */
  data class Week(val days: List<Day>, val more: Int)

  /**
   * Whether the card opens the sheet, and an open one may stay. Never on a personal or Family Home: the shared cards
   * stay composed under it, so the household's sheet would lie on top of that person's Home.
   */
  fun opens(enabled: Boolean, url: String?, home: WhosThereHomeView): Boolean =
      enabled && !url.isNullOrBlank() && !home.personal

  /**
   * Today and the next six days. An event is listed once: on the day it starts, or today if it started earlier.
   * An event marked private ([WhosThereContent.isPrivate]) always keeps only its time: this is the whole household's
   * calendar, so whoever stands here, the event can be somebody else's.
   */
  fun of(
      events: List<CalendarFeed.Event>,
      nowMillis: Long,
      use24: Boolean,
      timeZone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault(),
  ): Week {
    val words = Words(nowMillis, use24, timeZone, locale)
    val coming = events
        .filter { it.startMillis < words.starts[DAYS] && words.isComing(it, nowMillis) }
        .map { words.dayOf(it.startMillis) to it }
        .sortedWith(compareBy({ it.first }, { !it.second.allDay }, { it.second.startMillis }))
    val days = coming.take(MAX_EVENTS).groupBy({ it.first }, { it.second }).map { (day, listed) ->
      Day(words.heading(day), listed.map { entry(it, words.time(it, day)) })
    }
    return Week(days, (coming.size - MAX_EVENTS).coerceAtLeast(0))
  }

  private fun entry(event: CalendarFeed.Event, time: String): Entry {
    val hidden = WhosThereContent.isPrivate(event.title)
    val title = if (hidden) WhosThereContent.PRIVATE_LABEL else event.title
    val place = if (hidden) null else event.location?.trim()?.takeIf { it.isNotEmpty() }
    return Entry(title, time, place, listOfNotNull(title, time.replace(" – ", " to "), place).joinToString(", "))
  }

  private class Words(nowMillis: Long, use24: Boolean, timeZone: TimeZone, locale: Locale) {
    private val zone: ZoneId = timeZone.toZoneId()
    private val today: LocalDate = dateOf(nowMillis)

    /**
     * The first moment of each of the seven days, and of the one after them. Each from its own date: where the clock
     * changes at midnight a day can begin at 1 AM, and that hour must not carry over to the days after it.
     */
    val starts = LongArray(DAYS + 1) { startOf(today.plusDays(it.toLong())) }
    private val clock = SimpleDateFormat(if (use24) "HH:mm" else "h:mm a", locale).apply { this.timeZone = timeZone }
    private val weekday = SimpleDateFormat("EEEE", locale).apply { this.timeZone = timeZone }
    private val shortDay = SimpleDateFormat("EEE", locale).apply { this.timeZone = timeZone }
    private val shortDate = SimpleDateFormat("EEE, MMM d", locale).apply { this.timeZone = timeZone }

    private fun startOf(date: LocalDate): Long = date.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun dateOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

    /** The last day of an all-day event. By date: its end can be 1 AM where the clock changes at midnight. */
    private fun lastDate(event: CalendarFeed.Event): LocalDate {
      val first = dateOf(event.startMillis)
      val last = dateOf(event.endMillis).minusDays(1)
      return if (last < first) first else last
    }

    fun dayOf(millis: Long): Int = ChronoUnit.DAYS.between(today, dateOf(millis)).toInt().coerceAtLeast(0)

    /** Not over yet; an all-day event is over with its last date. */
    fun isComing(event: CalendarFeed.Event, nowMillis: Long): Boolean =
        if (event.allDay) lastDate(event) >= today else HomePresentationCalendar.isUpcoming(event, nowMillis)

    fun heading(day: Int): String = when (day) {
      0 -> "Today"
      1 -> "Tomorrow"
      else -> weekday.format(Date(starts[day]))
    }

    /** The when-line of [event] as listed under [day]; an end on another day names that day. */
    fun time(event: CalendarFeed.Event, day: Int): String {
      val dayEnd = starts[day + 1]
      if (event.allDay) {
        val last = lastDate(event)
        return if (last <= today.plusDays(day.toLong())) "All-day" else "All-day · until ${dayName(startOf(last))}"
      }
      val end = clock.format(Date(event.endMillis)) + if (event.endMillis <= dayEnd) "" else " ${dayName(event.endMillis)}"
      return when {
        event.startMillis < starts[0] -> "Until $end"
        event.endMillis <= event.startMillis -> clock.format(Date(event.startMillis))
        else -> "${clock.format(Date(event.startMillis))} – $end"
      }
    }

    /** "Fri" within these seven days; after them a weekday alone would be the wrong week. */
    private fun dayName(millis: Long): String =
        (if (millis < starts[DAYS]) shortDay else shortDate).format(Date(millis))
  }
}

/**
 * The sheet behind Home's Calendar card. [events] are the card's own and follow it; they can become empty while the
 * sheet is open or closing. Guests never see it: the card it belongs to is replaced ([GuestPolicy]); nor does a personal
 * Home ([CalendarWeek.opens]). [month] adds "Week | Month" at the top; it starts with the week.
 */
@Composable
internal fun CalendarWeekSheet(
    events: List<CalendarFeed.Event>,
    unavailable: Boolean,
    refreshing: Boolean,
    use24: Boolean,
    month: Boolean = CalendarMonth.OFFERED,
    onDismiss: () -> Unit,
) {
  // Minute clock: what is over leaves the sheet, and "Today" is right after midnight.
  val now by produceHomeState(System.currentTimeMillis()) {
    while (true) { value = System.currentTimeMillis(); delay(MINUTE_MS - value % MINUTE_MS) }
  }
  val week = remember(events, now, use24) { CalendarWeek.of(events, now, use24) }
  var showMonth by remember { mutableStateOf(false) }
  val inMonth = month && showMonth
  ApprovedHomeDialog(if (inMonth) "The next five weeks" else "The coming week", onDismiss) {
    if (month) CalendarWeekOrMonth(inMonth) { showMonth = it }
    if (inMonth && (events.isNotEmpty() || !unavailable && !refreshing)) {
      if (unavailable) ApprovedHomeWidgetMessage("Couldn’t refresh. Showing saved events.")
      CalendarMonthView(events, now, use24)
    } else if (week.days.isEmpty()) {
      ApprovedHomeWidgetMessage(when {
        unavailable -> "Calendar unavailable"
        refreshing -> "Loading calendar…"
        else -> "No events in the next 7 days"
      })
    } else {
      if (unavailable) ApprovedHomeWidgetMessage("Couldn’t refresh. Showing saved events.")
      week.days.forEach { CalendarWeekDay(it) }
      if (week.more > 0) ApprovedHomeWidgetMessage("And ${week.more} more")
    }
  }
}

@Composable
private fun CalendarWeekOrMonth(month: Boolean, onMonth: (Boolean) -> Unit) {
  HearthSegmented(
      segments = listOf(HearthSegment("Week"), HearthSegment("Month")),
      selectedIndex = if (month) 1 else 0,
      colors = HearthSegmentedDefaults.colors(LocalApprovedPalette.current),
      modifier = Modifier.fillMaxWidth(),
      fillWidth = true,
      cellModifier = { index, on, label ->
        Modifier.semantics { role = Role.Tab; selected = on; contentDescription = label }
            .tvFocusable(RoundedCornerShape(HearthSegmentedTokens.PillCorner), focusScale = 1f,
                ringColor = ApprovedHomePalette.Accent) { onMonth(index == 1) }
      })
}

@Composable
private fun CalendarWeekDay(day: CalendarWeek.Day) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(day.label, color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp,
        fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
    day.entries.forEach { CalendarWeekRow(it) }
  }
}

/** Title, time and place under each other, so a narrow column or large text wraps instead of squeezing. */
@Composable
internal fun CalendarWeekRow(entry: CalendarWeek.Entry) {
  Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = entry.spoken }.remoteScrollStop()
      .padding(horizontal = 8.dp, vertical = 8.dp).height(IntrinsicSize.Min),
      horizontalArrangement = Arrangement.spacedBy(18.dp)) {
    Box(Modifier.width(4.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(ApprovedHomePalette.Accent))
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(entry.title, color = ApprovedHomePalette.Text, fontSize = 24.sp, lineHeight = 32.sp,
          fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text(entry.time, color = ApprovedHomePalette.Secondary, fontSize = 20.sp, lineHeight = 28.sp)
      if (entry.place != null) Text(entry.place, color = ApprovedHomePalette.Secondary, fontSize = 20.sp, lineHeight = 28.sp,
          maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
  }
}

/** A row with no action that a TV remote can still stop at: that is what scrolls a long week. Touch never focuses it. */
@Composable
internal fun Modifier.remoteScrollStop(): Modifier {
  val source = remember { MutableInteractionSource() }
  val focused by source.collectIsFocusedAsState()
  val input = LocalInputModeManager.current
  val ring = if (focused) Modifier.border(3.dp, ApprovedHomePalette.Accent, RoundedCornerShape(12.dp)) else Modifier
  return this.then(ring).focusProperties { canFocus = input.inputMode != InputMode.Touch }
      .focusable(interactionSource = source)
}

private const val MINUTE_MS = 60_000L
