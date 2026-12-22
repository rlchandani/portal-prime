/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Raises a stream to full for an announcement, then puts the room's own level back — even a
 * muted (0) room hears the call. Repeated boosts keep the first saved level, and a level someone
 * changed meanwhile (volume keys) is left alone. Main thread only.
 */
internal class AnnouncementVolume(private val audio: Audio) {
  interface Audio {
    fun get(stream: Int): Int
    fun max(stream: Int): Int
    fun set(stream: Int, index: Int)
    /** How loud [index] plays, in dB; null when the system can't say. */
    fun db(stream: Int, index: Int): Float? = null
  }

  private data class Saved(val original: Int, val boostedTo: Int)
  private val saved = HashMap<Int, Saved>()

  /**
   * What to multiply another sound on [stream] by so that it stays at the level the person chose while [boost] has the
   * stream at its maximum. Ask before boosting; a second call during a boost still answers from the first level.
   */
  fun chosenShare(stream: Int): Float {
    val max = audio.max(stream)
    val chosen = saved[stream]?.original ?: audio.get(stream)
    return share(chosen, max, audio.db(stream, chosen), audio.db(stream, max))
  }

  fun boost(stream: Int) {
    if (stream in saved) return
    val original = audio.get(stream)
    val max = audio.max(stream)
    saved[stream] = Saved(original, max)
    if (original < max) audio.set(stream, max)
  }

  fun restore() {
    saved.forEach { (stream, s) -> if (s.original != s.boostedTo && audio.get(stream) == s.boostedTo) audio.set(stream, s.original) }
    saved.clear()
  }

  companion object {
    /** Pure. Without dB values the cube of the step errs on the quiet side of any stream's curve. */
    fun share(chosen: Int, max: Int, chosenDb: Float?, maxDb: Float?): Float = when {
      chosen <= 0 || max <= 0 -> 0f
      chosen >= max -> 1f
      chosenDb == null || maxDb == null || chosenDb.isNaN() || maxDb.isNaN() || maxDb.isInfinite() ->
        Math.pow(chosen.toDouble() / max, 3.0).toFloat()
      else -> Math.pow(10.0, (chosenDb - maxDb) / 20.0).toFloat().coerceIn(0f, 1f)
    }
  }

  /** [AudioManager]-backed audio; failures (e.g. Do Not Disturb policy) are logged, not thrown. */
  class System(private val manager: AudioManager) : Audio {
    override fun get(stream: Int) = manager.getStreamVolume(stream)
    override fun max(stream: Int) = manager.getStreamMaxVolume(stream)
    override fun db(stream: Int, index: Int): Float? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) null
        else runCatching { manager.getStreamVolumeDb(stream, index, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) }.getOrNull()
    override fun set(stream: Int, index: Int) {
      runCatching { manager.setStreamVolume(stream, index, 0) }
          .onFailure { Log.w("ImmortalAnnounce", "could not set stream $stream volume", it) }
    }
  }
}
