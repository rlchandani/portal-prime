/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Tomorrow as this Portal's clock has it: from its first moment until the first moment of the day after. */
internal data class TomorrowDay(val startMs: Long, val endMs: Long) {
  companion object {
    /** By local date: a day can have 23 or 25 hours, and can begin at 1 AM. */
    fun of(nowMs: Long, zone: TimeZone): TomorrowDay {
      val id = zone.toZoneId()
      val tomorrow = Instant.ofEpochMilli(nowMs).atZone(id).toLocalDate().plusDays(1)
      fun start(days: Long) = tomorrow.plusDays(days).atStartOfDay(id).toInstant().toEpochMilli()
      return TomorrowDay(start(0), start(1))
    }
  }
}

/** When the Tomorrow card shows and what its sheet says. Pure; JVM-tested. */
internal object Tomorrow {
  const val CARD_START_MINUTE = 18 * 60
  const val CARD_END_MINUTE = 23 * 60
  private const val DAY_MS = 86_400_000L
  private const val SAVED = "Couldn’t refresh the calendar. Showing saved events."

  /** [note] is a line above or instead of the [entries]; [more] counts events beyond [CalendarWeek.MAX_EVENTS]. */
  data class Events(val entries: List<CalendarWeek.Entry>, val more: Int = 0, val note: String? = null,
      val failed: Boolean = false)

  /** [read] after [shown]: a read that failed keeps the events that are already there. Both are of the same day. */
  fun refreshed(shown: Events?, read: Events): Events =
      if (read.failed && read.entries.isEmpty() && shown != null && shown.entries.isNotEmpty())
        shown.copy(note = SAVED, failed = true)
      else read

  data class DayWeather(val emoji: String, val range: String, val rain: String?, val spoken: String)

  /**
   * Whether the card and its sheet may be there at all. Not for guests, and not on a personal or Family Home: this is
   * the household's calendar.
   */
  fun allowed(enabled: Boolean, home: WhosThereHomeView, guests: Boolean): Boolean = enabled && !home.personal && !guests

  fun cardVisible(nowMs: Long, zone: TimeZone, hiddenDay: Long?): Boolean =
      BriefingPolicy.minuteOfDay(nowMs, zone) in CARD_START_MINUTE until CARD_END_MINUTE &&
          hiddenDay != BriefingPolicy.localDay(nowMs, zone)

  /** Everything that touches [day], also what began earlier. [read] is null when no calendar is added. */
  fun events(read: CalendarFeed.Result?, day: TomorrowDay, use24: Boolean, zone: TimeZone,
      locale: Locale = Locale.getDefault()): Events {
    if (read == null) return Events(emptyList(), note = "No calendar added. Add one in Settings › Widgets & Calendar.")
    // The coming week as it will be at tomorrow's first moment, without the days after it.
    val week = CalendarWeek.of(read.events.filter { it.startMillis < day.endMs }.map(WhosThereContent::forShared),
        day.startMs, use24, zone, locale)
    val entries = week.days.flatMap { it.entries }
    val note = when {
      read.unavailable && read.events.isEmpty() -> "Calendar unavailable"
      read.unavailable -> SAVED
      entries.isEmpty() -> "Nothing on the calendar"
      else -> null
    }
    return Events(entries, week.more, note, failed = read.unavailable)
  }

  /**
   * The forecast's day whose noon is in [day]; null when there is none. Not simply its second day: its own "today" can
   * be over already, or be another date at a weather location far away.
   */
  fun weather(forecast: Weather.Forecast?, day: TomorrowDay): DayWeather? {
    if (forecast == null) return null
    val firstNoon = (forecast.endsAt ?: return null) - DAY_MS / 2
    val found = forecast.days.withIndex()
        .firstOrNull { (place, one) -> firstNoon + (one.ahead ?: place) * DAY_MS in day.startMs until day.endMs }
        ?.value ?: return null
    val rain = found.rainChance?.let { "$it% chance of rain" }
    return DayWeather(Weather.emoji(found.code), "High ${found.hi}° · Low ${found.lo}°", rain,
        listOfNotNull(BriefingCopy.condition(found.code), "high ${found.hi}°", "low ${found.lo}°", rain).joinToString(", "))
  }

  /** The first alarm that will be heard in [day]: a skipped ring is not one, and a later ring today is not tomorrow's. */
  fun firstAlarm(upcoming: List<AlarmSkip.Upcoming>, day: TomorrowDay, zone: TimeZone): Pair<AlarmConfig.Config, Long>? =
      upcoming.mapNotNull { alarm -> ringIn(alarm, day, zone)?.let { alarm.alarm.config to it } }.minByOrNull { it.second }

  private fun ringIn(upcoming: AlarmSkip.Upcoming, day: TomorrowDay, zone: TimeZone): Long? {
    val next = upcoming.nextMs ?: return null
    val config = upcoming.alarm.config
    val ring = when {
      next >= day.startMs -> next
      config.days.isEmpty() -> null // rings today, once
      else -> AlarmConfig.nextTrigger(config, Calendar.getInstance(zone).apply { timeInMillis = day.startMs - 1 })
    }
    return ring?.takeIf { it < day.endMs }
  }

  fun alarmLine(first: Pair<AlarmConfig.Config, Long>?, use24: Boolean, zone: TimeZone,
      locale: Locale = Locale.getDefault()): String {
    val (config, at) = first ?: return "No alarm tomorrow"
    val time = SimpleDateFormat(if (use24) "HH:mm" else "h:mm a", locale).apply { timeZone = zone }.format(Date(at))
    return "$time · ${HomeAlarmSummary.label(config)}"
  }
}

/**
 * Reads what the sheet shows, once it is open. Every call does disk or network work: background dispatcher only. A
 * failure is logged by its kind alone, because its message can hold the calendar's secret address.
 */
internal object TomorrowLoader {
  private const val TAG = "ImmortalTomorrow"

  fun events(context: Context, day: TomorrowDay, zone: TimeZone): Tomorrow.Events =
      guarded("calendar", Tomorrow.Events(emptyList(), note = "Calendar unavailable", failed = true)) {
        val url = ScreensaverConfig.load(context).calendarUrl
        val read = if (url.isNullOrBlank()) null else CalendarFeed.read(url)
        Tomorrow.events(read, day, ImmortalSettings.use24HourClock(context), zone)
      }

  /** Null when the forecast couldn't be read. */
  fun weather(context: Context, day: TomorrowDay): TomorrowForecast? =
      guarded("weather", null) { forecast(Weather.fetchForecast(context), day) }

  internal fun forecast(read: Weather.Forecast?, day: TomorrowDay): TomorrowForecast? =
      read?.let { TomorrowForecast(Tomorrow.weather(it, day)) }

  fun alarm(context: Context, day: TomorrowDay, zone: TimeZone): String =
      guarded("alarms", "Alarms can’t be read right now") {
        Tomorrow.alarmLine(Tomorrow.firstAlarm(AlarmScheduler.upcoming(context), day, zone),
            ImmortalSettings.use24HourClock(context), zone)
      }

  private inline fun <T> guarded(what: String, fallback: T, block: () -> T): T =
      runCatching(block).getOrElse { Log.w(TAG, "$what unavailable: ${it.javaClass.simpleName}"); fallback }
}
