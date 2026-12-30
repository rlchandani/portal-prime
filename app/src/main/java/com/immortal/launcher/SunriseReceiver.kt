/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Fires at the sunrise-alarm time: launches the full-screen wake light, consumes a
 *  one-shot or arms the next repeating occurrence. */
class SunriseReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent?) {
    if (intent?.action != SunriseScheduler.ACTION_FIRE) return
    val saved = runCatching { SunriseConfig.load(context) }
        .onFailure { Log.w("ImmortalSunrise", "the sunrise light can't be read; it comes on", it) }.getOrNull()
    // Only an armed light is delivered, so one that reads as off because its settings can't be read comes on, as an alarm
    // in doubt rings; one that was turned off doesn't.
    val unread = saved == null || (!saved.enabled && SunriseConfig.unreadable(context))
    val cfg = if (saved == null || unread) SunriseConfig.unread() else saved
    if (cfg.enabled && AlarmLateness.tooLate(intent, cfg.hour, cfg.minute)) {
      Log.i("ImmortalSunrise", "sunrise delivered too late; the light stays off")
      AlarmScheduler.recover(context)
      return
    }
    val armed = AlarmLedgerStore.load(context).armed[WakeLightState.LEDGER_ID]
    // A one-time light has had its day, also when its settings can't take that now: they may be read again tomorrow.
    val overUnsaved = unread && armed?.let(AlarmLedger::config)?.days?.isEmpty() == true
    AlarmLedgerStore.edit(context) {
      if (overUnsaved) it.turnedOff(WakeLightState.LEDGER_ID) else it.delivered(WakeLightState.LEDGER_ID)
    }
    if (cfg.enabled) {
      // A ringing alarm already wakes the room; the light would open over Dismiss and Snooze.
      if (AlarmRinging.current() == null) openUnlessInCall(context, cfg)
      // Empty repeat days mean one-shot: retain its settings but stop tomorrow's rearm.
      // Nothing is written over settings that can't be read.
      if (cfg.days.isEmpty() && !unread) SunriseConfig.setEnabled(context, false)
    }
    // Cancel a consumed one-shot or arm the next matching weekday.
    if (unread && armed != null) SunriseScheduler.armNextDay(context, armed) else SunriseScheduler.reschedule(context)
  }

  /**
   * Whoever is talking on this Portal is up already, and the light would cover the call. One that is only ringing may go
   * unanswered beside somebody asleep, so the light waits for that and comes on if nobody took it.
   */
  private fun openUnlessInCall(context: Context, cfg: SunriseConfig.Config) {
    val call = CallNow.call ?: return openLight(context, cfg)
    if (!call.phase.beforeAnswer) {
      Log.i("ImmortalSunrise", "in a call; the light stays off")
      return
    }
    val app = context.applicationContext
    waiting().launch {
      val settled = CallNow.flow.first { it.call?.phase?.beforeAnswer != true }
      if (settled.call == null && AlarmRinging.current() == null) openLight(app, cfg)
    }
  }

  private fun openLight(context: Context, cfg: SunriseConfig.Config) {
    // Before anything touches the screen: an ending dream must already see that the light owns it.
    val light = WakeLightState.started(cfg.rampMinutes, cfg.chime)
    SleepScheduler.onWakingStarted(context)
    ScreenOwner.makeWay(context)
    showWakeLight(context, light)
  }

  /**
   * Bring up the wake light. A direct `startActivity` from a receiver is blocked by the
   * background-activity-launch rules on API 29+, so we use a **full-screen-intent
   * notification** — the sanctioned alarm-clock path — which the system promotes to a
   * full-screen activity even from the background / lock screen. We also try a direct
   * start (harmless on API 28 where it's allowed and is a no-op duplicate otherwise).
   */
  private fun showWakeLight(context: Context, light: WakeLightState.Light) {
    val activity =
        WakeLightActivity.intent(context, light)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    val pi =
        PendingIntent.getActivity(
            context, 0, activity,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    val nm = context.getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel =
          NotificationChannel(CHANNEL, "Sunrise alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Wakes the screen for the sunrise alarm"
          }
      nm.createNotificationChannel(channel)
    }
    val notif =
        Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Sunrise alarm")
            .setContentText("Good morning")
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setFullScreenIntent(pi, true)
            .build()
    runCatching { nm.notify(NOTIF_ID, notif) }
    // Best-effort direct launch too (allowed on API 28 / when the launcher is foreground).
    runCatching { context.startActivity(activity) }
  }

  companion object {
    private const val CHANNEL = "immortal_sunrise"
    private const val NOTIF_ID = 42101
    /** Where the light waits for a ringing call; replaceable so tests need no main thread. */
    internal var waiting: () -> CoroutineScope = { CoroutineScope(Dispatchers.Main) }

    internal fun clearNotification(context: Context) {
      runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
    }
  }
}
