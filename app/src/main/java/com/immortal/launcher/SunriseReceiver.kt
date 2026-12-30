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
   * The light would cover a call, so it waits for the end of one that rings or runs. Then it joins the ramp where it
   * would be by now; with the ramp over, it is reported as missed, like a light nobody turned off. The ledger remembers
   * that it waits, so a restart reports it too ([AlarmScheduler.recover]).
   */
  private fun openUnlessInCall(context: Context, cfg: SunriseConfig.Config) {
    val since = clock()
    if (CallNow.call == null) return openLight(context, cfg, since, joined = since)
    Log.i("ImmortalSunrise", "in a call; the light waits")
    val app = context.applicationContext
    val light = AlarmLedger.Missed(WakeLightState.LEDGER_ID, WakeLightState.LABEL, System.currentTimeMillis())
    waits = true
    AlarmLedgerStore.edit(app) { it.lightWaits(light) }
    waiting().launch {
      CallNow.flow.first { it.call == null }
      waits = false
      afterCall(app, light, cfg, since)
    }
  }

  /** [before]: the settings when the light was due; they may have been changed during the call. */
  private fun afterCall(app: Context, light: AlarmLedger.Missed, before: SunriseConfig.Config, since: Long) {
    val cfg = if (SunriseConfig.unreadable(app)) before else runCatching { SunriseConfig.load(app) }.getOrDefault(before)
    val joined = clock()
    when {
      AlarmLedgerStore.load(app).lightWaiting != light -> Log.i("ImmortalSunrise", "an alarm was stopped during the call; no light")
      // An alarm, or the next light, wakes the room.
      SunriseConfig.turnedOff(app) || ScreenOwner.waking() != null -> AlarmLedgerStore.edit(app) { it.lightDone(light) }
      joined - since < cfg.rampMinutes * 60_000L -> {
        openLight(app, cfg, since, joined)
        AlarmLedgerStore.edit(app) { it.lightDone(light) }
      }
      else -> MissedAlarms.notify(app, AlarmLedgerStore.edit(app) { it.lightDone(light, missed = true) })
    }
  }

  /** [since]: when the ramp began, [joined]: when the light comes on, both on [MonotonicMs]'s clock. */
  private fun openLight(context: Context, cfg: SunriseConfig.Config, since: Long, joined: Long) {
    // Before anything touches the screen: an ending dream must already see that the light owns it.
    val light = WakeLightState.started(cfg.rampMinutes, cfg.chime, now = since, joinedMs = joined)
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
    /** Where the light waits for a call to end; replaceable so tests need no main thread. */
    internal var waiting: () -> CoroutineScope = { CoroutineScope(Dispatchers.Main) }
    internal var clock: () -> Long = MonotonicMs::now
    /** A light waits in this process, so the ledger's entry needs no rescue. */
    @Volatile internal var waits = false

    internal fun clearNotification(context: Context) {
      runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
    }
  }
}
