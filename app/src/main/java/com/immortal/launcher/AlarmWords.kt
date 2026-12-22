/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The alarm sentences Settings, Tools and Home share, so no two screens disagree about what will ring. Pure. */
internal object AlarmWords {
  /** Everything that decides what the household is told, read in one go. */
  data class Facts(val alarms: List<MoreAlarms.Alarm>, val ledger: AlarmLedger, val nowMs: Long, val use24: Boolean,
      val zone: TimeZone = TimeZone.getDefault(), val locale: Locale = Locale.getDefault())

  fun time(atMs: Long, use24: Boolean, zone: TimeZone, locale: Locale = Locale.getDefault()): String =
      format(if (use24) "HH:mm" else "h:mm a", atMs, zone, locale)

  /** "07:05" or "7:05 AM" for a time of day, whatever the date. */
  fun time(hour: Int, minute: Int, use24: Boolean): String = when {
    use24 -> String.format(Locale.ROOT, "%02d:%02d", hour, minute)
    else -> String.format(Locale.ROOT, "%d:%02d %s", if (hour % 12 == 0) 12 else hour % 12, minute, if (hour < 12) "AM" else "PM")
  }

  /** "today at 07:00", "yesterday at 07:00", "Tue 5 Jan at 07:00". */
  fun dayAndTime(atMs: Long, nowMs: Long, use24: Boolean, zone: TimeZone, locale: Locale = Locale.getDefault()): String {
    val day = when (localDay(atMs, zone)) {
      localDay(nowMs, zone) -> "today"
      localDay(nowMs, zone, -1) -> "yesterday"
      else -> format("EEE d MMM", atMs, zone, locale)
    }
    return "$day at ${time(atMs, use24, zone, locale)}"
  }

  /** "Next: Wed 3 Jan, 07:00", naming the alarm when it isn't the main one; "No alarm is on." only when true. */
  fun next(f: Facts): String {
    val (config, at) = HomeAlarmSummary.soonest(f.alarms, f.nowMs, f.zone) ?: return "No alarm is on."
    val main = f.alarms.firstOrNull { it.id == MoreAlarms.MAIN_ID }?.config
    val label = HomeAlarmSummary.label(config)
    val whose = if (config == main || label == "Alarm") "" else " · $label"
    return "Next: " + format("EEE d MMM, ", at, f.zone, f.locale) + time(at, f.use24, f.zone, f.locale) + whose
  }

  /** "Also on: 06:00 on weekdays, 09:00 once"; null when only the main alarm is on. */
  fun others(f: Facts): String? = f.alarms.filter { it.id != MoreAlarms.MAIN_ID && it.config.enabled }
      .sortedBy { it.config.hour * 60 + it.config.minute }.ifEmpty { null }
      ?.joinToString(", ", prefix = "Also on: ", postfix = ". Change them in Tools › Alarm.") {
        time(it.config.hour, it.config.minute, f.use24) + " " + com.immortal.launcher.jarvis.AlarmDays.spoken(it.config.days).ifEmpty { "once" }
      }

  /** "Snoozed until 07:09"; null when nothing is snoozed. */
  fun snoozed(f: Facts): String? = f.ledger.snoozes.values.minByOrNull { it.atMs }
      ?.let { "Snoozed until ${time(it.atMs, f.use24, f.zone, f.locale)}" }

  /** "Missed alarm: today at 07:00", or every one of them; null when none was missed in the last day. */
  fun missed(f: Facts): String? = f.ledger.recentMissed(f.nowMs).ifEmpty { null }?.let { all ->
    all.joinToString(", ", if (all.size == 1) "Missed alarm: " else "Missed alarms: ") {
      dayAndTime(it.atMs, f.nowMs, f.use24, f.zone, f.locale)
    }
  }

  /** The next thing to ring as a minute of the day, a snooze included; null when nothing will. */
  fun nextMinuteOfDay(f: Facts): Int? = listOfNotNull(f.ledger.snoozes.values.minOfOrNull { it.atMs },
      HomeAlarmSummary.soonest(f.alarms, f.nowMs, f.zone)?.second).minOrNull()?.let { at ->
    Calendar.getInstance(f.zone).apply { timeInMillis = at }.let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
  }

  /** The Tools tile: "Snoozed until 07:09", "06:00 · Repeating", "Off". */
  fun tile(f: Facts): String {
    snoozed(f)?.let { return it }
    val (config, _) = HomeAlarmSummary.soonest(f.alarms, f.nowMs, f.zone) ?: return "Off"
    return "${time(config.hour, config.minute, f.use24)} · ${if (config.days.isEmpty()) "Once" else "Repeating"}"
  }

  fun facts(context: android.content.Context, nowMs: Long = System.currentTimeMillis()) = Facts(MoreAlarms.all(context),
      AlarmLedgerStore.load(context), nowMs, ImmortalSettings.use24HourClock(context))

  private fun format(pattern: String, atMs: Long, zone: TimeZone, locale: Locale) =
      SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(Date(atMs))

  private fun localDay(ms: Long, zone: TimeZone, plusDays: Int = 0): Int = Calendar.getInstance(zone).run {
    timeInMillis = ms; add(Calendar.DAY_OF_YEAR, plusDays); get(Calendar.YEAR) * 1000 + get(Calendar.DAY_OF_YEAR)
  }
}
