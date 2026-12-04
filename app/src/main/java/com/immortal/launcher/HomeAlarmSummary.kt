/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import java.util.TimeZone

/**
 * Which alarm Home talks about: the soonest armed one of every alarm (the main one and the ones
 * Jarvis added), the same pick the Today widget makes. With none armed, the main alarm is shown off.
 */
internal object HomeAlarmSummary {
  data class Shown(val config: AlarmConfig.Config, val remainingMinutes: Long?)

  fun label(config: AlarmConfig.Config): String = config.label.trim().ifEmpty { "Alarm" }

  /** The soonest armed alarm and its trigger time, or null when none is armed. */
  fun soonest(
      alarms: List<MoreAlarms.Alarm>,
      nowMs: Long,
      timeZone: TimeZone = TimeZone.getDefault(),
  ): Pair<AlarmConfig.Config, Long>? {
    val from = Calendar.getInstance(timeZone)
    return alarms.mapNotNull { alarm ->
      from.timeInMillis = nowMs
      AlarmConfig.nextTrigger(alarm.config, from)?.let { alarm.config to it }
    }.minByOrNull { it.second }
  }

  fun shown(alarms: List<MoreAlarms.Alarm>, nowMs: Long, timeZone: TimeZone = TimeZone.getDefault()): Shown {
    val next = soonest(alarms, nowMs, timeZone)
        ?: return Shown(main(alarms), null)
    return Shown(next.first, homeAlarmRemainingMinutes(next.first, nowMs, timeZone))
  }

  /** "Wake up · in 1 hr 30 min", or "No alarm set". */
  fun caption(shown: Shown): String {
    val minutes = shown.remainingMinutes ?: return "No alarm set"
    return "${label(shown.config)} · in ${minutes / 60} hr ${minutes % 60} min"
  }

  private fun main(alarms: List<MoreAlarms.Alarm>): AlarmConfig.Config =
      (alarms.firstOrNull { it.id == MoreAlarms.MAIN_ID } ?: alarms.firstOrNull())?.config
          ?: AlarmConfig.Config(enabled = false, hour = 7, minute = 0, label = "Alarm", days = emptySet())
}
