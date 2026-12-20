/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.util.Log
import com.immortal.launcher.ChimeConfig
import com.immortal.launcher.R

/**
 * The instant "heard you" tone (res/raw/wake_heard, ~180 ms, soft). Jarvis's card takes ~1 s to appear after the word,
 * which read as "slow to react" (owner, 2026-12-05); this plays the moment a wake fires, before arbitration and the card.
 * Preloaded into a [SoundPool] so the play call itself is immediate. Skipped when turned off or in quiet hours.
 */
internal object WakeEarcon {
  private const val TAG = "HearthpaneWake"
  private const val VOLUME = 0.55f
  // Written once by [preload] on the main thread, read by [play] on the capture thread (OWW fires play it there).
  @Volatile private var pool: SoundPool? = null
  @Volatile private var soundId = 0
  @Volatile private var ready = false

  fun preload(context: Context) {
    if (pool != null) return
    val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    val p = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(attrs).build()
    p.setOnLoadCompleteListener { _, _, status -> ready = status == 0 }
    soundId = runCatching { p.load(context.applicationContext, R.raw.wake_heard, 1) }
        .onFailure { Log.w(TAG, "wake tone failed to load", it) }.getOrDefault(0)
    pool = p
  }

  /**
   * Play now if enabled and outside quiet hours. Any thread (SoundPool.play is thread-safe): an openWakeWord fire calls
   * it from the capture thread so the tone isn't queued behind the main thread (~230 ms live, 2026-12-20). Never throws.
   */
  fun play(context: Context) {
    if (!JarvisWakeConfig.load(context).wakeSound) return
    if (runCatching { ChimeConfig.isQuietNow(context, quietMinute()) }.getOrDefault(false)) return
    val p = pool ?: return preload(context)
    if (!ready || soundId == 0) return
    runCatching { p.play(soundId, VOLUME, VOLUME, 1, 0, 1f) }.onFailure { Log.w(TAG, "wake tone failed", it) }
  }

  private fun quietMinute(): Int = com.immortal.launcher.BriefingPolicy.minuteOfDay(System.currentTimeMillis(),
      java.util.TimeZone.getDefault())
}
