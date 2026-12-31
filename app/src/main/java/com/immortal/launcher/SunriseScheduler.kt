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
   * Settings that can't be read leave whatever is armed: [armed], as the ledger had it before it was called late.
   */
  internal fun arm(context: Context, late: Boolean,
      armed: AlarmLedger.Armed? = AlarmLedgerStore.load(context).armed[WakeLightState.LEDGER_ID]) {
    val cfg = runCatching { SunriseConfig.load(context) }
        .onFailure { Log.w("ImmortalSunrise", "the sunrise light can't be read; what is armed stays", it) }.getOrNull()
    val now = AlarmLedgerStore.now(context)
    if (cfg?.enabled != true && armed != null && SunriseConfig.unreadable(context)) {
      // A one-time light long past has no next day. It stays in the ledger for [AlarmScheduler.recover] to report missed.
      if (late || !stillArmed(context, armed, now))
        unreadTime(armed, late, now)?.let { set(context, armed.spec, it, now) }
      return
    }
    if (cfg == null) return
    val at = SunriseConfig.nextTrigger(cfg, Calendar.getInstance().apply { timeInMillis = now.wallMs })
        ?.let { if (late) now.wallMs else it }
    set(context, AlarmLedger.spec(cfg), at, now)
  }

  /** A light that can't be read came on as [rang]: only the ledger knows its next day. A one-time light is over. */
  internal fun armNextDay(context: Context, rang: AlarmLedger.Armed) {
    val now = AlarmLedgerStore.now(context)
    set(context, rang.spec, nextDay(rang, now), now)
  }

  /** No longer armed, and kept off; the result is that of [AlarmScheduler.silenceUnreadable]. */
  internal fun silenceUnreadable(context: Context): Boolean? {
    if (!SunriseConfig.unreadable(context)) return null
    set(context, "", null, AlarmLedgerStore.now(context))
    return AlarmLedgerStore.saved(context) { it.turnedOff(WakeLightState.LEDGER_ID) }
  }

  /** Its time hasn't passed and this boot has armed it. */
  private fun stillArmed(context: Context, armed: AlarmLedger.Armed, now: AlarmLedger.Moment): Boolean =
      armed.atMs > now.wallMs && pi(context, 0L, create = false) != null

  /** When a light that can't be read comes on: now, at the time it was armed for, or (long past) on its next day. */
  private fun unreadTime(armed: AlarmLedger.Armed, late: Boolean, now: AlarmLedger.Moment): Long? = when {
    late -> now.wallMs
    now.wallMs - armed.atMs <= AlarmLedger.LATE_MS -> armed.atMs
    else -> nextDay(armed, now)
  }

  /** Null for a one-time light: it has had its day. */
  private fun nextDay(armed: AlarmLedger.Armed, now: AlarmLedger.Moment): Long? =
      AlarmLedger.config(armed)?.takeIf { it.days.isNotEmpty() }
          ?.let { AlarmConfig.nextTrigger(it, Calendar.getInstance().apply { timeInMillis = now.wallMs }) }

  /** Arms the light for [at] in place of what is armed; null only cancels that. */
  private fun set(context: Context, spec: String, at: Long?, now: AlarmLedger.Moment) {
    pi(context, 0L, create = false)?.let { alarms(context).cancel(it); it.cancel() }
    AlarmLedgerStore.edit(context) { it.armedFor(WakeLightState.LEDGER_ID, WakeLightState.LABEL, spec, at, now) }
    if (at == null) return
    val p = pi(context, at, create = true) ?: return
    WakeAlarmClock.set(context, at, p, SunriseSettingsActivity::class.java)
  }
}
