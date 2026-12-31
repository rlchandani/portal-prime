/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log

/**
 * Which alarm Home talks about: one that is snoozed, else the soonest armed one of every alarm (the main one and the
 * others), a skipped ring left out, the same pick the Today widget makes. With none armed, the main alarm is shown off.
 */
internal object HomeAlarmSummary {
  /**
   * The [alarm] on the card, whose switch this is. [on]: it will ring, be it only from its snooze. [held]: it is shown
   * because the household has just touched its switch; when that turned it off, [nextMinutes] is until another one rings.
   */
  data class Shown(val alarm: MoreAlarms.Alarm, val remainingMinutes: Long?, val on: Boolean = alarm.config.enabled,
      val held: Boolean = false, val nextMinutes: Long? = null) {
    val config: AlarmConfig.Config get() = alarm.config
  }

  /** The alarms beyond the main one. [unread]: they can't be read, but these are armed, so they are what will ring. */
  data class Others(val alarms: List<MoreAlarms.Alarm>, val unread: Boolean = false)

  /** Never closes the screen. Never arm or save from it. */
  fun others(context: Context): Others {
    val saved = MoreAlarms.loadForScreen(context)
    if (saved.isNotEmpty()) return Others(saved)
    val armed = runCatching { ShownAlarm.unread(context).filter { it.id != MoreAlarms.MAIN_ID } }
        .onFailure { Log.w("ImmortalAlarm", "what is armed can't be read", it) }.getOrDefault(emptyList())
    return Others(armed, unread = armed.isNotEmpty())
  }

  fun label(config: AlarmConfig.Config): String = config.label.trim().ifEmpty { "Alarm" }

  /** The soonest alarm that will be heard and when it rings, or null when none is armed. */
  fun soonest(upcoming: List<AlarmSkip.Upcoming>): Pair<AlarmConfig.Config, Long>? =
      first(upcoming)?.let { (alarm, at) -> alarm.config to at }

  private fun first(upcoming: List<AlarmSkip.Upcoming>): Pair<MoreAlarms.Alarm, Long>? =
      upcoming.mapNotNull { u -> u.nextMs?.let { u.alarm to it } }.minByOrNull { it.second }

  /**
   * [touched] is the alarm whose switch was touched, as it was wanted. It stays while that is being saved ([saving]),
   * and once off until Home is opened again, so the touch can be taken back; not when it was changed elsewhere since.
   */
  fun shown(upcoming: List<AlarmSkip.Upcoming>, nowMs: Long, snoozes: Collection<AlarmLedger.Snooze> = emptyList(),
      touched: MoreAlarms.Alarm? = null, saving: Boolean = false): Shown {
    if (touched != null && (saving || (!touched.config.enabled && upcoming.any { it.alarm == touched })))
      return held(touched, upcoming, nowMs, snoozes)
    val snoozedId = snoozes.minByOrNull { it.atMs }?.id
    upcoming.firstOrNull { it.alarm.id == snoozedId }?.let { u ->
      return Shown(u.alarm, u.nextMs?.let { homeAlarmRemainingMinutes(u.alarm.config, nowMs, next = it) }, on = true)
    }
    val (alarm, at) = first(upcoming) ?: return Shown(main(upcoming.map { it.alarm }), null)
    return Shown(alarm, homeAlarmRemainingMinutes(alarm.config, nowMs, next = at))
  }

  private fun held(alarm: MoreAlarms.Alarm, upcoming: List<AlarmSkip.Upcoming>, nowMs: Long,
      snoozes: Collection<AlarmLedger.Snooze>): Shown {
    if (alarm.config.enabled) return Shown(alarm, homeAlarmRemainingMinutes(alarm.config, nowMs), held = true)
    val rings = upcoming.filter { it.alarm.id != alarm.id }.mapNotNull { it.nextMs } +
        snoozes.filter { it.id != alarm.id }.map { it.atMs }
    return Shown(alarm, null, held = true, nextMinutes = rings.minOrNull()?.let { minutesUntil(it, nowMs) })
  }

  /** "Wake up · in 1 hr 30 min", "Gym · off. Next alarm in 2 hr 0 min", or "No alarm set". */
  fun caption(shown: Shown): String {
    shown.remainingMinutes?.let { return "${label(shown.config)} · in ${duration(it)}" }
    return shown.nextMinutes?.let { "${label(shown.config)} · off. Next alarm in ${duration(it)}" } ?: "No alarm set"
  }

  private fun duration(minutes: Long) = "${minutes / 60} hr ${minutes % 60} min"

  /** Any partial minute rounded up, as in [homeAlarmRemainingMinutes]. */
  private fun minutesUntil(atMs: Long, nowMs: Long): Long = ((atMs - nowMs).coerceAtLeast(0L) + MINUTE_MS - 1) / MINUTE_MS

  private const val MINUTE_MS = 60_000L

  private fun main(alarms: List<MoreAlarms.Alarm>): MoreAlarms.Alarm =
      alarms.firstOrNull { it.id == MoreAlarms.MAIN_ID } ?: alarms.firstOrNull()
          ?: MoreAlarms.Alarm(MoreAlarms.MAIN_ID, AlarmConfig.Config(enabled = false, hour = 7, minute = 0, label = "Alarm", days = emptySet()))
}
