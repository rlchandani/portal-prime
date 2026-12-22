/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.util.Calendar
import java.util.TimeZone

/** Whether replacing or restarting the app now could cost somebody their alarm. */
internal object AlarmWatch {
  /** True while an alarm or the light is on or snoozed, or one comes due within [withinMs]. Unreadable counts as near. */
  fun near(context: Context, nowMs: Long, withinMs: Long): Boolean = runCatching {
    ScreenOwner.waking() != null || near(MoreAlarms.all(context).map { it.config }, SunriseConfig.load(context),
        AlarmLedgerStore.load(context), nowMs, withinMs)
  }.onFailure { Log.w("ImmortalAlarm", "alarms unreadable; treating one as near", it) }.getOrDefault(true)

  /** Pure. */
  fun near(alarms: List<AlarmConfig.Config>, sunrise: SunriseConfig.Config, ledger: AlarmLedger, nowMs: Long,
      withinMs: Long, zone: TimeZone = TimeZone.getDefault()): Boolean {
    if (ledger.ringing != null || ledger.snoozes.isNotEmpty()) return true
    val from = Calendar.getInstance(zone).apply { timeInMillis = nowMs }
    return (alarms.map { AlarmConfig.nextTrigger(it, from) } + SunriseConfig.nextTrigger(sunrise, from))
        .any { it != null && it - nowMs <= withinMs }
  }
}
