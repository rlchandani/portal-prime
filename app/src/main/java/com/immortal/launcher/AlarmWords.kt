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
  /**
   * Everything that decides what the household is told, read in one go. [upcoming] is each alarm's next ring with skips
   * counted; [skipOn] is the switch in Settings; [sunrise] is read only while something is skipped; [refusals] are the
   * alarms Android didn't take as asked.
   */
  data class Facts(val alarms: List<MoreAlarms.Alarm>, val ledger: AlarmLedger, val nowMs: Long, val use24: Boolean,
      val zone: TimeZone = TimeZone.getDefault(), val locale: Locale = Locale.getDefault(),
      val upcoming: List<AlarmSkip.Upcoming> = alarms.map { AlarmSkip.plain(it, nowMs, zone) },
      val skipOn: Boolean = false, val sunrise: SunriseConfig.Config? = null,
      val refusals: Map<Int, AlarmArmed> = emptyMap())

  /** A light this long before a skipped ring, or less, belongs to it. */
  private const val SUNRISE_LEAD_MS = 60 * 60_000L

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

  /** "Next: Wed 3 Jan, 07:00", naming the alarm when it isn't the main one; "No alarm is on." only when true. Null: Android refused all. */
  fun next(f: Facts): String? {
    val (config, at) = HomeAlarmSummary.soonest(f.upcoming) ?: return if (wontRing(f) == null) "No alarm is on." else null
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

  /** "Skipped Wed 07:00"; null when [alarm] skips nothing. */
  fun skipped(f: Facts, alarm: AlarmSkip.Upcoming): String? = alarm.skippedMs?.let {
    "Skipped " + format("EEE ", it, f.zone, f.locale) + time(it, f.use24, f.zone, f.locale)
  }

  /**
   * "The sunrise light still comes on at 06:40, with a chime at the end" (if it has one), when it belongs to the ring
   * [alarm] skips and hasn't started.
   */
  fun sunriseStays(f: Facts, alarm: AlarmSkip.Upcoming): String? {
    val skippedMs = alarm.skippedMs ?: return null
    val light = f.sunrise ?: return null
    // A one-time light comes on at its very next time, not on the skipped day. The search excludes its own start.
    val fromMs = if (light.days.isEmpty()) f.nowMs else maxOf(f.nowMs, skippedMs - SUNRISE_LEAD_MS - 1)
    val at = SunriseConfig.nextTrigger(light, Calendar.getInstance(f.zone).apply { timeInMillis = fromMs }) ?: return null
    if (at > skippedMs || skippedMs - at > SUNRISE_LEAD_MS) return null
    return "The sunrise light still comes on at ${time(at, f.use24, f.zone, f.locale)}" +
        if (light.chime) ", with a chime at the end" else ""
  }

  /**
   * [alarms] as a screen has them right now, with the skips of [f], which is read in the background and may be a moment
   * behind: a skip is used only for the very alarm it was read with and until its time. A refused alarm has no next ring.
   */
  fun upcoming(alarms: List<MoreAlarms.Alarm>, f: Facts?, nowMs: Long): List<AlarmSkip.Upcoming> = alarms.map { alarm ->
    val next = f?.upcoming?.firstOrNull { it.alarm == alarm && it.skippedMs != null && it.skippedMs > nowMs }
        ?: AlarmSkip.plain(alarm, nowMs)
    if (f?.refusals?.get(alarm.id) == AlarmArmed.REFUSED) next.copy(nextMs = null) else next
  }

  /** Why [alarm], which is on, may not ring as it says: "Android refused this alarm, so it won’t ring. …"; else null. */
  fun refused(f: Facts?, alarm: MoreAlarms.Alarm, whose: String = "this alarm"): String? =
      refused(f?.refusals?.get(alarm.id)?.takeIf { alarm.config.enabled }, whose)

  /** The same for what Android made of one alarm that is on. */
  fun refused(armed: AlarmArmed?, whose: String = "this alarm"): String? = when (armed) {
    AlarmArmed.REFUSED -> "Android refused $whose, so it won’t ring. Turn it off and on again to try once more."
    AlarmArmed.MAYBE_LATE -> "Android may ring $whose late: it doesn’t let Hearthpane set exact alarms."
    AlarmArmed.ON_TIME, null -> null
  }

  /** [refused] for every alarm; those other than the main one are named by their time. */
  fun refusals(f: Facts): List<String> = f.alarms.mapNotNull {
    if (it.id == MoreAlarms.MAIN_ID) refused(f, it)
    else refused(f, it, "the ${time(it.config.hour, it.config.minute, f.use24)} alarm")
  }

  /** "07:00 alarm won’t ring", for the first one Android refused; null when it refused none. */
  fun wontRing(f: Facts): String? = f.alarms.firstOrNull { it.config.enabled && f.refusals[it.id] == AlarmArmed.REFUSED }
      ?.let { "${time(it.config.hour, it.config.minute, f.use24)} alarm won’t ring" }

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
      HomeAlarmSummary.soonest(f.upcoming)?.second).minOrNull()?.let { at ->
    Calendar.getInstance(f.zone).apply { timeInMillis = at }.let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
  }

  /** The Tools tile: "Snoozed until 07:09", "07:00 alarm won’t ring", "06:00 · Repeating", "Off". */
  fun tile(f: Facts): String {
    (snoozed(f) ?: wontRing(f))?.let { return it }
    val (config, _) = HomeAlarmSummary.soonest(f.upcoming) ?: return "Off"
    return "${time(config.hour, config.minute, f.use24)} · ${if (config.days.isEmpty()) "Once" else "Repeating"}"
  }

  fun facts(context: android.content.Context, nowMs: Long = System.currentTimeMillis()): Facts {
    val alarms = ShownAlarm.all(context)
    val upcoming = AlarmScheduler.upcoming(context, alarms, nowMs)
    return Facts(alarms, AlarmLedgerStore.load(context), nowMs, ImmortalSettings.use24HourClock(context),
        upcoming = upcoming, skipOn = AlarmSkipConfig.load(context).enabled,
        sunrise = if (upcoming.any { it.skippedMs != null }) SunriseConfig.load(context) else null,
        refusals = AlarmRefusals.all.value)
  }

  private fun format(pattern: String, atMs: Long, zone: TimeZone, locale: Locale) =
      SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(Date(atMs))

  private fun localDay(ms: Long, zone: TimeZone, plusDays: Int = 0): Int = Calendar.getInstance(zone).run {
    timeInMillis = ms; add(Calendar.DAY_OF_YEAR, plusDays); get(Calendar.YEAR) * 1000 + get(Calendar.DAY_OF_YEAR)
  }
}
