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
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import java.util.TimeZone

/** Tells the household about an alarm nobody answered, or that was due while the Portal was off. */
internal object MissedAlarms {
  private const val CHANNEL = "immortal_alarm_missed"
  private const val NOTIF_ID = 42103
  private const val TAG = "ImmortalAlarm"

  /** The system note mainstream clock apps leave; Home's banner ([MissedAlarmBanner]) is what people will see. */
  fun notify(context: Context, ledger: AlarmLedger) {
    val now = System.currentTimeMillis()
    val missed = ledger.recentMissed(now).ifEmpty { return }
    Log.i(TAG, "missed alarms: ${missed.joinToString { "${it.id} due ${it.atMs}" }}")
    runCatching {
      val nm = context.getSystemService(NotificationManager::class.java)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Missed alarms", NotificationManager.IMPORTANCE_LOW))
      }
      val open = PendingIntent.getActivity(context, 1, Intent(context, AlarmSettingsActivity::class.java),
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
      nm.notify(NOTIF_ID, Notification.Builder(context, CHANNEL).setSmallIcon(R.mipmap.ic_launcher)
          .setContentTitle(if (missed.size == 1) "Missed alarm" else "${missed.size} missed alarms")
          .setContentText(missed.joinToString { "${it.label} · ${AlarmWords.dayAndTime(it.atMs, now,
              ImmortalSettings.use24HourClock(context), TimeZone.getDefault())}" })
          .setAutoCancel(true).setContentIntent(open).build())
    }.onFailure { Log.w(TAG, "missed alarm note failed", it) }
  }

  /** Someone has seen them. */
  fun seen(context: Context) {
    AlarmLedgerStore.edit(context) { it.missedSeen() }
    runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
  }
}
