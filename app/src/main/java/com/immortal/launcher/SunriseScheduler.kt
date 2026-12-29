/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.Calendar

/** Arms the next sunrise-alarm fire via AlarmManager; [SunriseReceiver] launches the
 *  wake light. Re-armed on boot and app start, and rescheduled after each fire. */
object SunriseScheduler {
  const val ACTION_FIRE = "com.immortal.launcher.SUNRISE_FIRE"
  private const val RC = 0x5A1B

  private fun alarms(c: Context) = c.getSystemService(AlarmManager::class.java)

  private fun pi(c: Context, dueMs: Long, create: Boolean): PendingIntent? {
    val flags = (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE) or
        PendingIntent.FLAG_IMMUTABLE
    val intent = Intent(c, SunriseReceiver::class.java).setAction(ACTION_FIRE).putExtra(AlarmLateness.EXTRA_DUE, dueMs)
    return PendingIntent.getBroadcast(c, RC, intent, flags)
  }

  /** Cancel any pending alarm and arm the next one per the saved config. */
  fun reschedule(context: Context) = arm(context, late = false)

  /**
   * As [reschedule], or now when [late]: it came due moments ago while the Portal was off ([AlarmScheduler.recover]).
   * Settings that can't be opened leave whatever is armed.
   */
  internal fun arm(context: Context, late: Boolean) {
    val cfg = runCatching { SunriseConfig.load(context) }
        .onFailure { Log.w("ImmortalSunrise", "the sunrise light can't be read; what is armed stays", it) }.getOrNull() ?: return
    pi(context, 0L, create = false)?.let { alarms(context).cancel(it); it.cancel() }
    val now = AlarmLedgerStore.now(context)
    val at = SunriseConfig.nextTrigger(cfg, Calendar.getInstance().apply { timeInMillis = now.wallMs })
        ?.let { if (late) now.wallMs else it }
    AlarmLedgerStore.edit(context) { it.armedFor(WakeLightState.LEDGER_ID, WakeLightState.LABEL, AlarmLedger.spec(cfg), at, now) }
    if (at == null) return
    val p = pi(context, at, create = true) ?: return
    WakeAlarmClock.set(context, at, p, SunriseSettingsActivity::class.java)
  }
}
