/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * When reminders are due and how a due one announces itself in THIS room. Pure.
 * - Quiet hours (the chime's window): never a sound, the banner only.
 * - A household reminder chimes in every room.
 * - A person's reminder chimes only where that person is the one recognised on Home; elsewhere
 *   it is a quiet banner. Its title shows only if it isn't private, or the owner is here alone.
 */
internal object ReminderDue {
  /** A reminder missed by more than this (Portal off, asleep) is not announced late. */
  const val LATE_LIMIT_MS = 6L * 60 * 60_000

  data class Decision(val sound: Boolean, val showTitle: Boolean)

  /** [ownerHere]: the owner's personal Home is up on this Portal; [hidePrivate]: [WhosThereUi.hidePrivate]. */
  fun decide(r: Reminder, quietHours: Boolean, ownerHere: Boolean, hidePrivate: Boolean): Decision {
    if (r.household) return Decision(sound = !quietHours, showTitle = true)
    return Decision(sound = !quietHours && ownerHere, showTitle = !r.private || (ownerHere && !hidePrivate))
  }

  /** Identifies one due moment, so an edited due time rings again but a restart doesn't. */
  fun key(r: Reminder): String = "${r.id}@${r.dueMs ?: 0L}"

  /** Open reminders due now (not long overdue) that haven't been announced here yet, earliest first. */
  fun dueNow(s: ReminderState, nowMs: Long, announced: Set<String>): List<Reminder> =
      s.live.filter { r ->
        val due = r.dueMs ?: return@filter false
        r.open && due <= nowMs && nowMs - due <= LATE_LIMIT_MS && key(r) !in announced
      }.sortedBy { it.dueMs }

  /** The next future due time, for the alarm, or null. */
  fun nextDue(s: ReminderState, nowMs: Long): Long? = s.live.mapNotNull { r -> r.dueMs?.takeIf { r.open && it > nowMs } }.minOrNull()

  /** Past its due time and still to do; the same rule as the Tools card's "1 overdue". */
  fun isOverdue(r: Reminder, nowMs: Long): Boolean = r.open && r.dueMs != null && r.dueMs < nowMs

  /**
   * What a list on screen says about [r]: "Overdue" as soon as its time has passed, else [tag]. A done one is
   * never overdue: it keeps its time, or its date when that was an earlier day. Null without a due time.
   */
  fun screenTag(r: Reminder, nowMs: Long, zone: TimeZone, use24: Boolean, locale: Locale = Locale.getDefault()): String? {
    val due = r.dueMs ?: return null
    return when {
      isOverdue(r, nowMs) -> OVERDUE
      dayOf(due, zone) < dayOf(nowMs, zone) -> date(due, zone, locale)
      else -> tag(due, nowMs, zone, use24, locale)
    }
  }

  /** The tag on a personal Home: a household reminder says "Home" until it is overdue. */
  fun homeTag(row: ReminderVisibility.Row, nowMs: Long, zone: TimeZone, use24: Boolean, locale: Locale = Locale.getDefault()): String? =
      if (row.mine || isOverdue(row.reminder, nowMs)) screenTag(row.reminder, nowMs, zone, use24, locale) else "Home"

  /** The alert banner's time: the clock time during the minute it is due, "Overdue" after that. */
  fun bannerTime(r: Reminder, nowMs: Long, zone: TimeZone, use24: Boolean, locale: Locale = Locale.getDefault()): String? {
    val due = r.dueMs ?: return null
    return if (nowMs - due < MINUTE_MS) clock(due, zone, use24, locale) else OVERDUE
  }

  /** The time a reminder gets when only a day is picked, as the sheet names it. */
  fun defaultTime(use24: Boolean): String = if (use24) "$DEFAULT_HOUR:00" else "$DEFAULT_HOUR am"

  /**
   * "6 pm" / "18:00" for any time today, passed or not, "Tomorrow", "3 days", or a date; "Overdue" for an
   * earlier day; null without a due time. Screens use [screenTag], which builds on this; Jarvis has words of its own
   * for a day ([com.immortal.launcher.jarvis.HearthpaneReminders]) and doesn't read it.
   */
  fun tag(dueMs: Long?, nowMs: Long, zone: TimeZone, use24: Boolean, locale: Locale = Locale.getDefault()): String? {
    val due = dueMs ?: return null
    val days = dayOf(due, zone) - dayOf(nowMs, zone)
    return when {
      days < 0 -> OVERDUE
      days == 0L -> clock(due, zone, use24, locale)
      days == 1L -> "Tomorrow"
      days < 7 -> "$days days"
      else -> date(due, zone, locale)
    }
  }

  private fun date(ms: Long, zone: TimeZone, locale: Locale): String =
      java.text.SimpleDateFormat("d MMM", locale).apply { timeZone = zone }.format(java.util.Date(ms))

  /** "22 Jan", with its year when that isn't the year of [today]; both are days as [dayOf] counts them. */
  fun dayLabel(day: Long, today: Long, locale: Locale = Locale.getDefault()): String {
    fun year(d: Long) = Calendar.getInstance(UTC).apply { timeInMillis = d * DAY_MS }.get(Calendar.YEAR)
    val label = date(day * DAY_MS, UTC, locale)
    return if (year(day) == year(today)) label else "$label ${year(day)}"
  }

  /** "6 pm", "6:30 pm" or "18:30". */
  fun clock(ms: Long, zone: TimeZone, use24: Boolean, locale: Locale = Locale.getDefault()): String {
    val c = Calendar.getInstance(zone).apply { timeInMillis = ms }
    val h = c.get(Calendar.HOUR_OF_DAY)
    val m = c.get(Calendar.MINUTE)
    if (use24) return String.format(Locale.ROOT, "%d:%02d", h, m)
    val h12 = if (h % 12 == 0) 12 else h % 12
    val half = if (h < 12) "am" else "pm"
    return if (m == 0) "$h12 $half" else String.format(locale, "%d:%02d %s", h12, m, half)
  }

  /** The next time [hour]:[minute] happens at or after [nowMs] (today, else tomorrow). */
  fun nextAt(hour: Int, minute: Int, nowMs: Long, zone: TimeZone): Long {
    val c = Calendar.getInstance(zone).apply {
      timeInMillis = nowMs
      set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    if (c.timeInMillis <= nowMs) c.add(Calendar.DAY_OF_YEAR, 1)
    return c.timeInMillis
  }

  /** [hour]:[minute] on the local calendar day [yyyy]-[mm]-[dd], or null for an impossible date. */
  fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int, zone: TimeZone): Long? {
    if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59) return null
    val c = Calendar.getInstance(zone).apply { isLenient = false; clear(); set(year, month - 1, day, hour, minute, 0) }
    return runCatching { c.timeInMillis }.getOrNull()
  }

  /**
   * The sheet's day choices for the day [today] ([dayOf]): "No time", "Today", "Tomorrow", then the next five weekday
   * names; and the date of [saved], a day counted from [today], when it is none of these.
   */
  fun dayOptions(today: Long, locale: Locale = Locale.getDefault(), saved: Int? = null): List<Pair<String, Int?>> {
    val fmt = java.text.SimpleDateFormat("EEEE", locale).apply { timeZone = UTC }
    return listOf<Pair<String, Int?>>("No time" to null, "Today" to 0, "Tomorrow" to 1) +
        (2..6).map { n -> fmt.format(java.util.Date((today + n) * DAY_MS)) to n } +
        listOfNotNull(saved?.takeIf { it !in 0..6 }?.let { n -> date((today + n) * DAY_MS, UTC, locale) to n })
  }

  /**
   * The due time for the sheet's choice [dayOffset], counted from [today]: the [dayOf] its choices were made for,
   * not the current day, so the day on screen is the day saved, also after midnight. 9:00 when only a day is
   * picked. Null for "No time", or when that moment has passed at [nowMs].
   */
  fun dueOn(today: Long, dayOffset: Int?, clock: ReminderTimeText.Clock?, nowMs: Long, zone: TimeZone): Long? {
    if (dayOffset == null) return null
    val day = Calendar.getInstance(UTC).apply { timeInMillis = (today + dayOffset) * DAY_MS }
    val due = Calendar.getInstance(zone).apply {
      clear()
      set(day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH),
          clock?.hour ?: DEFAULT_HOUR, clock?.minute ?: 0, 0)
    }.timeInMillis
    return due.takeIf { it > nowMs }
  }

  /**
   * The due time for [dayOffset] days from today at [clock] (9:00 when only a day is picked),
   * or null for "No time". Null too when it would already be in the past ([past] tells which).
   */
  fun dueFrom(dayOffset: Int?, clock: ReminderTimeText.Clock?, nowMs: Long, zone: TimeZone): Long? {
    if (dayOffset == null) return null
    val c = Calendar.getInstance(zone).apply {
      timeInMillis = plusDays(nowMs, dayOffset, zone)
      set(Calendar.HOUR_OF_DAY, clock?.hour ?: DEFAULT_HOUR); set(Calendar.MINUTE, clock?.minute ?: 0)
      set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    return c.timeInMillis.takeIf { it > nowMs }
  }

  /** The day of a saved due time, counted from today (negative for an earlier day); null without one. */
  fun dayOffsetOf(dueMs: Long?, nowMs: Long, zone: TimeZone): Int? =
      dueMs?.let { (dayOf(it, zone) - dayOf(nowMs, zone)).toInt() }

  private fun plusDays(nowMs: Long, n: Int, zone: TimeZone): Long =
      Calendar.getInstance(zone).apply { timeInMillis = nowMs; add(Calendar.DAY_OF_YEAR, n) }.timeInMillis

  private const val DEFAULT_HOUR = 9
  private const val OVERDUE = "Overdue"
  private const val MINUTE_MS = 60_000L

  /** Local epoch day. */
  fun dayOf(ms: Long, zone: TimeZone): Long = Math.floorDiv(ms + zone.getOffset(ms), DAY_MS)

  private const val DAY_MS = 86_400_000L
  private val UTC: TimeZone = TimeZone.getTimeZone("UTC")
}
