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
import java.util.concurrent.Executors

/**
 * Schedules the ambient audio cues via AlarmManager:
 *  - a top-of-the-hour alarm for the hourly chime and/or spoken time, which
 *    re-arms itself for the next hour each time it fires;
 *  - one-shot alarms at today's sunrise and sunset for the golden-hour tone,
 *    re-armed (for tomorrow) when they fire.
 *
 * Call [reschedule] on boot, app start, and whenever the chime settings change;
 * it arms exactly the alarms the current config needs and cancels the rest.
 */
object ChimeScheduler {
  private const val TAG = "ImmortalChime"
  internal val goldenWork = GoldenHourWork()
  private val goldenExecutor by lazy {
    Executors.newSingleThreadExecutor { task ->
      Thread(task, "ImmortalSolarChime").apply { isDaemon = true }
    }
  }

  const val ACTION_HOURLY = "com.immortal.launcher.CHIME_HOURLY"
  const val ACTION_GOLDEN_SUNRISE = "com.immortal.launcher.CHIME_SUNRISE"
  const val ACTION_GOLDEN_SUNSET = "com.immortal.launcher.CHIME_SUNSET"

  const val ACTION_GOLDEN_RETRY = "com.immortal.launcher.CHIME_GOLDEN_RETRY"

  /** How soon the sun times are asked for again after a failed lookup. */
  internal const val GOLDEN_RETRY_MS = 30 * 60_000L

  internal const val RC_HOURLY = 2001
  private const val RC_SUNRISE = 2002
  private const val RC_SUNSET = 2003
  internal const val RC_GOLDEN_RETRY = 2004

  private fun alarms(c: Context) = c.getSystemService(AlarmManager::class.java)

  private fun pi(c: Context, action: String, rc: Int, create: Boolean, dueMs: Long = 0L): PendingIntent? {
    val flags =
        (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE) or
            PendingIntent.FLAG_IMMUTABLE
    val intent = Intent(c, ChimeReceiver::class.java)
    // FLAG_UPDATE_CURRENT puts the new time into an alarm that is already armed.
    if (create) intent.putExtra(AlarmLateness.EXTRA_DUE, dueMs)
    return PendingIntent.getBroadcast(c, rc, intent.setAction(action), flags)
  }

  private fun setAlarm(c: Context, atMs: Long, action: String, rc: Int) {
    val p = pi(c, action, rc, create = true, dueMs = atMs) ?: return
    runCatching { alarms(c).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, p) }
        .onFailure {
          runCatching { alarms(c).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, p) }
        }
  }

  private fun cancel(c: Context, action: String, rc: Int) {
    pi(c, action, rc, create = false)?.let { alarms(c).cancel(it); it.cancel() }
  }

  /** Arm/cancel every cue alarm to match the current [ChimeConfig]. */
  fun reschedule(context: Context) {
    val cfg = ChimeConfig.load(context)

    if (cfg.hourlyChimeOn || cfg.spokenTimeOn) {
      setAlarm(context, nextTopOfHour(), ACTION_HOURLY, RC_HOURLY)
    } else {
      cancel(context, ACTION_HOURLY, RC_HOURLY)
    }

    if (cfg.goldenHourOn) {
      // Allocate the ticket before queueing; obsolete work skips its network request.
      requestGoldenHour(context)
    } else {
      goldenWork.cancel {
        cancel(context, ACTION_GOLDEN_SUNRISE, RC_SUNRISE)
        cancel(context, ACTION_GOLDEN_SUNSET, RC_SUNSET)
        cancel(context, ACTION_GOLDEN_RETRY, RC_GOLDEN_RETRY)
      }
    }
  }

  /** Re-arm the hourly alarm for the next top of the hour (called from the receiver). */
  fun rearmHourly(context: Context) {
    val cfg = ChimeConfig.load(context)
    if (cfg.hourlyChimeOn || cfg.spokenTimeOn) {
      setAlarm(context, nextTopOfHour(), ACTION_HOURLY, RC_HOURLY)
    }
  }

  /** Fetch once off the main thread; always release a receiver's pending result. */
  fun requestGoldenHour(context: Context, onFinished: () -> Unit = {}) {
    val app = context.applicationContext ?: context
    val token = goldenWork.begin { ChimeConfig.load(app).goldenHourOn }
    if (token == null) { onFinished(); return }
    goldenExecutor.execute {
      try {
        if (goldenWork.isCurrent(token) && ChimeConfig.load(app).goldenHourOn) {
          armGoldenHour(app, token, Weather.fetchSunDays(app), System.currentTimeMillis())
        }
      } catch (error: Exception) {
        Log.w(TAG, "Solar chime scheduling unavailable: ${error.javaClass.simpleName}")
      } finally {
        onFinished()
      }
    }
  }

  /**
   * Arms the next sunrise and sunset. [days] null: the lookup failed, so times already armed stay and it is tried again
   * later. After both had fired nothing else was left to ask, and the tones stopped until the app restarted.
   */
  internal fun armGoldenHour(context: Context, token: Long, days: List<Weather.SunTimes>?, now: Long) {
    val enabled = { ChimeConfig.load(context).goldenHourOn }
    if (days == null) {
      goldenWork.commit(token, enabled) {
        setAlarm(context, now + GOLDEN_RETRY_MS, ACTION_GOLDEN_RETRY, RC_GOLDEN_RETRY)
        Log.i(TAG, "Sun times unavailable; trying again later")
      }
      return
    }
    val next = nextGoldenHourTimes(days, now)
    goldenWork.commit(token, enabled) {
      cancel(context, ACTION_GOLDEN_RETRY, RC_GOLDEN_RETRY)
      next.sunriseMillis?.let { setAlarm(context, it, ACTION_GOLDEN_SUNRISE, RC_SUNRISE) }
          ?: cancel(context, ACTION_GOLDEN_SUNRISE, RC_SUNRISE)
      next.sunsetMillis?.let { setAlarm(context, it, ACTION_GOLDEN_SUNSET, RC_SUNSET) }
          ?: cancel(context, ACTION_GOLDEN_SUNSET, RC_SUNSET)
      Log.i(TAG, "Next solar chimes armed")
    }
  }

  internal data class GoldenHourTimes(val sunriseMillis: Long?, val sunsetMillis: Long?)

  internal fun nextGoldenHourTimes(days: List<Weather.SunTimes>, now: Long): GoldenHourTimes =
      GoldenHourTimes(
          days.map { it.sunriseMillis }.filter { it > now }.minOrNull(),
          days.map { it.sunsetMillis }.filter { it > now }.minOrNull(),
      )

  private fun nextTopOfHour(): Long {
    val c = Calendar.getInstance()
    c.add(Calendar.HOUR_OF_DAY, 1)
    c.set(Calendar.MINUTE, 0)
    c.set(Calendar.SECOND, 0)
    c.set(Calendar.MILLISECOND, 0)
    return c.timeInMillis
  }
}
