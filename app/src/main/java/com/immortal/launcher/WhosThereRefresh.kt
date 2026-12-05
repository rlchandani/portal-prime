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
 * When the Who's-there status pill next changes by the clock alone: a quiet-hours edge (only with quiet hours on)
 * or a pause ending. [WhosThere] schedules one refresh for that moment instead of polling; without it "Off until
 * 8:00" stayed up at 9:00 and an ended pause kept saying "Paused" (found 2026-12-04). Pure (WhosThereRefreshTest).
 */
internal object WhosThereRefresh {
  fun next(nowMs: Long, quietOn: Boolean, quietStartMin: Int, quietEndMin: Int, pausesUntilMs: List<Long>,
      zone: TimeZone = TimeZone.getDefault()): Long? {
    val candidates = pausesUntilMs.filter { it > nowMs }.toMutableList()
    if (quietOn && quietStartMin != quietEndMin) {
      candidates += nextMinute(nowMs, quietStartMin, zone)
      candidates += nextMinute(nowMs, quietEndMin, zone)
    }
    return candidates.minOrNull()
  }

  /** The next wall-clock time at [minuteOfDay], strictly after [nowMs]. */
  private fun nextMinute(nowMs: Long, minuteOfDay: Int, zone: TimeZone): Long = Calendar.getInstance(zone).apply {
    timeInMillis = nowMs
    set(Calendar.HOUR_OF_DAY, minuteOfDay / 60); set(Calendar.MINUTE, minuteOfDay % 60)
    set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    if (timeInMillis <= nowMs) add(Calendar.DAY_OF_YEAR, 1)
  }.timeInMillis
}
