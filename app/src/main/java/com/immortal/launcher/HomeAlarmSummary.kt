/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Which alarm Home talks about: the soonest armed one of every alarm (the main one and the ones
 * Jarvis added), a skipped ring left out, the same pick the Today widget makes. With none armed, the main alarm is shown off.
 */
internal object HomeAlarmSummary {
  data class Shown(val config: AlarmConfig.Config, val remainingMinutes: Long?)

  fun label(config: AlarmConfig.Config): String = config.label.trim().ifEmpty { "Alarm" }

  /** The soonest alarm that will be heard and when it rings, or null when none is armed. */
  fun soonest(upcoming: List<AlarmSkip.Upcoming>): Pair<AlarmConfig.Config, Long>? =
      upcoming.mapNotNull { u -> u.nextMs?.let { u.alarm.config to it } }.minByOrNull { it.second }

  fun shown(upcoming: List<AlarmSkip.Upcoming>, nowMs: Long): Shown {
    val (config, at) = soonest(upcoming) ?: return Shown(main(upcoming.map { it.alarm }), null)
    return Shown(config, homeAlarmRemainingMinutes(config, nowMs, next = at))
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
