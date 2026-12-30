/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.immortal.launcher.jarvis.wake.WakeAudioFacts
import java.util.Calendar

/**
 * Whether an ambient cue (hourly chime, spoken time, sunrise and sunset tones, a note's chime) may sound now. One that
 * may not is left out, never made up for later. Timers, alarms and the doorbell don't ask here.
 */
internal object ChimeCues {
  private const val TAG = "ImmortalChime"
  /**
   * Android delivers every overdue alarm at once when the clock jumps forward, as after a power cut: without this the
   * three o'clock chime sounded at 3:17.
   */
  const val LATE_MS = 2 * 60_000L
  /** The time is spoken a beat after the chime so they don't overlap. */
  const val SPEAK_AFTER_CHIME_MS = 1_400L

  /** Replaceable so tests can hold back what comes after the chime. */
  internal var later: (Long, () -> Unit) -> Unit = { delayMs, block ->
    Handler(Looper.getMainLooper()).postDelayed(block, delayMs)
  }

  /** Pure. [dueMs] is 0 for an alarm armed by a version that didn't say when it was meant for: that one is on time. */
  fun tooLate(dueMs: Long, nowMs: Long): Boolean = dueMs > 0L && nowMs - dueMs > LATE_MS

  /** A call (ours, Meta's or another app's), a ringing alarm, the sunrise light or a critical alert. Unreadable: yes. */
  fun roomIsTaken(context: Context): Boolean = runCatching {
    ScreenOwner.interrupting() != null || CallNow.call != null ||
        // A handoff left over from last evening is not a call.
        DreamPolicy.inStockHandoff && !DreamPolicy.bridgeIsStale(DreamPolicy.bridgeAt, System.currentTimeMillis()) ||
        WakeAudioFacts.read(context.getSystemService(AudioManager::class.java)).systemCall
  }.getOrElse {
    Log.w(TAG, "can't tell whether there is a call; staying silent", it)
    true
  }

  /** Why the cue meant for [dueMs] stays silent, for the log; null when it may sound. */
  private fun silence(context: Context, cfg: ChimeConfig.Settings, dueMs: Long, now: Calendar): String? {
    val minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
    return when {
      cfg.quietHoursOn && ChimeConfig.inQuietWindow(minute, cfg.quietStartMin, cfg.quietEndMin) -> "quiet hours"
      tooLate(dueMs, now.timeInMillis) -> "too late"
      roomIsTaken(context) -> "a call or an alarm"
      else -> null
    }
  }

  /** The hourly chime and the spoken time, as far as they are on. */
  fun hourly(context: Context, dueMs: Long, now: Calendar = Calendar.getInstance()) {
    val cfg = ChimeConfig.load(context)
    silence(context, cfg, dueMs, now)?.let {
      Log.i(TAG, "hourly cue suppressed ($it)")
      return
    }
    if (cfg.hourlyChimeOn) ChimePlayer.playChime(context)
    // Asks again by itself whether it may be heard: a call can begin in between.
    if (cfg.spokenTimeOn)
        later(if (cfg.hourlyChimeOn) SPEAK_AFTER_CHIME_MS else 0L) { ChimePlayer.speakTime(context, now) }
    Log.i(TAG, "hourly cue fired (chime=${cfg.hourlyChimeOn} speak=${cfg.spokenTimeOn})")
  }

  fun goldenHour(context: Context, sunrise: Boolean, dueMs: Long, now: Calendar = Calendar.getInstance()) {
    val cfg = ChimeConfig.load(context)
    if (!cfg.goldenHourOn) return
    silence(context, cfg, dueMs, now)?.let {
      Log.i(TAG, "golden-hour tone suppressed ($it)")
      return
    }
    if (sunrise) ChimePlayer.playSunriseTone(context) else ChimePlayer.playSunsetTone(context)
    Log.i(TAG, "golden-hour tone fired (sunrise=$sunrise)")
  }
}
