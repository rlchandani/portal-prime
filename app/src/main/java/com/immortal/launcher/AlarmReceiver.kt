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
import java.util.Calendar

/** Fires at the alarm time: starts the chime, launches the full-screen ringing screen, then
 *  arms the next occurrence. */
class AlarmReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent?) {
    if (intent == null) return
    val snooze = intent.action == AlarmScheduler.ACTION_SNOOZE
    if (!snooze && intent.action != AlarmScheduler.ACTION_FIRE) return
    val id = intent.getIntExtra(AlarmRinging.EXTRA_ID, MoreAlarms.MAIN_ID)
    val main = id == MoreAlarms.MAIN_ID
    val stored = runCatching { AlarmScheduler.settledConfig(context, id) }
        .onFailure { Log.w("ImmortalAlarm", "alarm $id can't be read", it) }.getOrNull()
    // Only an armed alarm is delivered. One that reads as off or gone because its settings can't be read rings; one
    // that was really turned off or removed doesn't.
    val unread = !snooze && stored?.enabled != true && AlarmScheduler.unreadable(context, id)
    // A snoozed ring of an alarm deleted meanwhile still rings once, under its own label.
    val cfg = if (unread) unreadConfig(context, id)
        else stored ?: if (snooze) AlarmConfig.Config(false, 0, 0, "Alarm", emptySet()) else return
    if (!AlarmDeliveryPolicy.shouldRing(cfg.enabled, snooze)) return
    if (!snooze && AlarmLateness.tooLate(intent, cfg.hour, cfg.minute)) {
      // The clock jumped past it (often: set again after a power cut). Not now, and still on for its next time.
      Log.i("ImmortalAlarm", "alarm $id delivered too late; not ringing")
      AlarmScheduler.recover(context)
      return
    }
    // Nothing is written over settings that can't be read.
    val rang = snooze || (!unread && rangAsSaved(context, id, cfg))
    val label = intent.getStringExtra(AlarmRingActivity.EXTRA_LABEL)?.takeIf { snooze } ?: cfg.label
    // Before anything touches the screen: an ending dream must already see that the alarm owns it.
    val ring = AlarmRinging.started(id, label)
    // A one-time alarm has had its day, also when its settings can't take that now: they may be read again later.
    // Not if they are newer than the ledger: it may repeat by now.
    val overUnsaved = unread && !AlarmLedgerStore.mayBeBehind(context, if (main) AlarmConfig.PREFS else MoreAlarms.PREFS) &&
        AlarmLedgerStore.load(context).armed[id]?.let { AlarmLedger.config(it) }?.days?.isEmpty() == true
    AlarmLedgerStore.edit(context) {
      (if (overUnsaved) it.turnedOff(id) else it).ringStarted(id, label, AlarmLedgerStore.now(context))
    }
    AlarmScheduler.snoozeDelivered(context, id)
    SleepScheduler.onWakingStarted(context)
    AlarmSound.start(context) { AlarmRinging.unanswered(context.applicationContext, ring) }
    ScreenOwner.makeWay(context)
    showAlert(context, ring)
    if (!AlarmDeliveryPolicy.shouldAdvanceSchedule(snooze)) return
    AlarmScheduler.forgetSkip(context, id)
    if (cfg.days.isEmpty() && rang) {
      // One-shot alarm (no repeat days): turn it off after firing so it doesn't re-arm for the
      // same time tomorrow. Disabling makes nextTrigger return null, so no new alarm is scheduled.
      // One that was saved again meanwhile has yet to ring, so it stays on.
      // If the disk refuses, it is still on everywhere and is armed for its next time.
      runCatching {
        if (main) AlarmConfig.turnOffIfStill(context, cfg)
        else MoreAlarms.edit(context) { all -> all.map { if (it.id == id && it.config == cfg) it.copy(config = it.config.copy(enabled = false)) else it } }
      }.onFailure { Log.w("ImmortalAlarm", "alarm $id not switched off after its ring", it) }
    }
    // Re-arm the next matching weekday (a no-op for a now-disabled one-shot).
    if (main) AlarmScheduler.reschedule(context, cancelSnooze = false) else AlarmScheduler.rescheduleMore(context)
  }

  /** Stands in for alarm [id] whose settings can't be read: due now, once, under the name it was armed with. */
  private fun unreadConfig(context: Context, id: Int): AlarmConfig.Config {
    val now = Calendar.getInstance()
    return AlarmConfig.Config(true, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE),
        AlarmLedgerStore.load(context).armed[id]?.label ?: "Alarm", emptySet())
  }

  /** False when [saved] was saved while an older version's ring was on its way: the ledger then has another time. */
  private fun rangAsSaved(context: Context, id: Int, saved: AlarmConfig.Config): Boolean {
    val armed = AlarmLedgerStore.load(context).armed[id] ?: return true
    return armed.spec == AlarmLedger.spec(saved) && armed.atMs <= System.currentTimeMillis() + EARLY_MS
  }

  /**
   * Bring up the ringing screen. A direct `startActivity` from a receiver is blocked by the
   * background-activity-launch rules on API 29+, so we use a **full-screen-intent
   * notification** — the sanctioned alarm-clock path — which the system promotes to a
   * full-screen activity even from the background / lock screen. We also try a direct
   * start (harmless on API 28 where it's allowed and is a no-op duplicate otherwise).
   */
  private fun showAlert(context: Context, ring: AlarmRinging.Ring) {
    val activity =
        AlarmRingActivity.intent(context, ring)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    val pi =
        PendingIntent.getActivity(
            context, 0, activity,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    val nm = context.getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel =
          NotificationChannel(CHANNEL, "Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Wakes the screen for the alarm"
          }
      nm.createNotificationChannel(channel)
    }
    val notif =
        Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(ring.label)
            .setContentText("Alarm")
            .setContentIntent(pi)
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setFullScreenIntent(pi, true)
            .build()
    runCatching { nm.notify(NOTIF_ID, notif) }
    // Best-effort direct launch too (allowed on API 28 / when the launcher is foreground).
    runCatching { context.startActivity(activity) }
  }

  companion object {
    private const val CHANNEL = "immortal_alarm"
    private const val NOTIF_ID = 42102
    private const val EARLY_MS = 60_000L

    internal fun clearNotification(context: Context) {
      context.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
    }
  }
}
