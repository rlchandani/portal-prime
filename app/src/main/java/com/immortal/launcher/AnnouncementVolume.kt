/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Raises a stream to full for an announcement, then puts the room's own level back — even a
 * muted (0) room hears the call. Repeated boosts keep the first saved level, and a level someone
 * changed meanwhile (volume keys) is left alone. The old level is also kept in [memory]: an app that ends during the
 * announcement puts it back when it starts again ([recover]). Main thread only.
 */
internal class AnnouncementVolume(private val audio: Audio, private val memory: Memory = Forgets,
    private val moment: () -> Moment = { Moment(OverlayHoldRecord.UNKNOWN_BOOT, 0L) }) {
  interface Audio {
    fun get(stream: Int): Int
    fun max(stream: Int): Int
    fun set(stream: Int, index: Int)
    /** How loud [index] plays, in dB; null when the system can't say. */
    fun db(stream: Int, index: Int): Float? = null
  }

  /** Time since the start [boot] of the Portal: nobody can set this clock. */
  data class Moment(val boot: Int, val upMs: Long)

  /** The lifted stream, the level it must go back to, and since when. */
  data class Lift(val stream: Int, val original: Int, val boostedTo: Int, val at: Moment)

  /** Keeps the lifts longer than this process lives. */
  interface Memory {
    fun read(): List<Lift>
    fun write(lifts: List<Lift>)
  }

  private object Forgets : Memory {
    override fun read(): List<Lift> = emptyList()
    override fun write(lifts: List<Lift>) = Unit
  }

  private val saved = HashMap<Int, Lift>()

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
    saved[stream] = Lift(stream, original, max, moment())
    if (original >= max) return
    memory.write(saved.values.filter { it.original != it.boostedTo }) // before the lift, or an end in between would lose the level
    audio.set(stream, max)
  }

  fun restore() {
    if (saved.isEmpty()) return
    saved.values.forEach(::putBack)
    saved.clear()
    memory.write(emptyList())
  }

  /**
   * Once, at the start of the app: the last one ended while a stream was lifted. Only right after that the full level is
   * surely ours. Later somebody may want it so, and an alarm that is too loud is better than one nobody hears.
   */
  fun recover() {
    val left = memory.read().ifEmpty { return }
    val now = moment()
    left.filter { surelyOurs(it.at, now) }.forEach(::putBack)
    memory.write(emptyList())
  }

  private fun surelyOurs(lifted: Moment, now: Moment): Boolean =
      now.boot != OverlayHoldRecord.UNKNOWN_BOOT && lifted.boot == now.boot && now.upMs - lifted.upMs in 0..RECOVER_MS

  private fun putBack(lift: Lift) {
    if (lift.original != lift.boostedTo && audio.get(lift.stream) == lift.boostedTo) audio.set(lift.stream, lift.original)
  }

  companion object {
    /** An announcement takes 12 s at most, and Android starts Home again within seconds. */
    const val RECOVER_MS = 60_000L

    /** Pure. Without dB values the cube of the step errs on the quiet side of any stream's curve. */
    fun share(chosen: Int, max: Int, chosenDb: Float?, maxDb: Float?): Float = when {
      chosen <= 0 || max <= 0 -> 0f
      chosen >= max -> 1f
      chosenDb == null || maxDb == null || chosenDb.isNaN() || maxDb.isNaN() || maxDb.isInfinite() ->
        Math.pow(chosen.toDouble() / max, 3.0).toFloat()
      else -> Math.pow(10.0, (chosenDb - maxDb) / 20.0).toFloat().coerceIn(0f, 1f)
    }
  }

  /** [Memory] in the app's settings, one entry per lifted stream: "original/lifted to/boot/time". */
  class Saved(private val prefs: SharedPreferences) : Memory {
    override fun read(): List<Lift> = prefs.all.mapNotNull { (stream, levels) ->
      val (original, boostedTo, boot, upMs) = (levels as? String)?.split('/')?.mapNotNull(String::toLongOrNull)
          ?.takeIf { it.size == 4 } ?: return@mapNotNull null
      Lift(stream.toIntOrNull() ?: return@mapNotNull null, original.toInt(), boostedTo.toInt(), Moment(boot.toInt(), upMs))
    }

    override fun write(lifts: List<Lift>) {
      val edit = prefs.edit().clear()
      lifts.forEach { edit.putString("${it.stream}", "${it.original}/${it.boostedTo}/${it.at.boot}/${it.at.upMs}") }
      edit.apply()
    }

    companion object {
      fun of(context: Context) = Saved(context.getSharedPreferences("immortal_announcement_volume", Context.MODE_PRIVATE))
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
