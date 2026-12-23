/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Plays the alarm's ringing sound. Rather than the harsh system alarm klaxon, it synthesizes a
 * soft ascending three-note bell chime (A major) that loops gently with a pause between repeats —
 * pleasant but still attention-getting. Holds a brief wake lock so it keeps sounding with the screen
 * off, and auto-silences after [AUTO_SILENCE_MS] (10 min, the usual default of clock apps). The ringing screen calls [stop] on dismiss.
 */
object AlarmSound {

  internal const val AUTO_SILENCE_MS = 10 * 60_000L
  /** The chime grows from [START_GAIN] to the household's own alarm volume over this long, never past it. */
  private const val RAMP_MS = 60_000L
  private const val RAMP_STEP_MS = 1_000L
  private const val START_GAIN = 0.35f
  private const val DUCK_GAIN = 0.2f
  private const val SAMPLE_RATE = 44_100

  private val handler by lazy { Handler(Looper.getMainLooper()) }
  private var track: AudioTrack? = null
  private var fallback: Ringtone? = null
  private var wakeLock: PowerManager.WakeLock? = null
  private var gainStep: Runnable? = null
  private var others: LowerOthers.Hold? = null
  @Volatile private var startedMs = 0L
  @Volatile private var duckedUntilMs = 0L
  @Volatile private var chosenShare = 1f

  val isRinging: Boolean
    get() = track != null || fallback?.isPlaying == true

  /** Rings for [AUTO_SILENCE_MS], then calls [onUnanswered]. A second alarm while one rings gets its own full time. */
  fun start(context: Context, onUnanswered: () -> Unit = {}) {
    val app = context.applicationContext
    handler.removeCallbacksAndMessages(null)
    handler.postDelayed({ stop(app); onUnanswered() }, AUTO_SILENCE_MS)
    startedMs = MonotonicMs.now()
    if (isRinging) {
      applyGain()
      runCatching { wakeLock?.acquire(AUTO_SILENCE_MS + 5_000L) }
      lowerOthers(app)
      return
    }

    runCatching {
      val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
      wakeLock =
          pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "immortal:alarm").apply {
            setReferenceCounted(false)
            acquire(AUTO_SILENCE_MS + 5_000L)
          }
    }

    val started = runCatching { startChime() }.getOrDefault(false)
    if (!started) runCatching { startFallback(app) }
    applyGain()
    lowerOthers(app)
  }

  /** Once it sounds, and again for a second alarm; the new hold comes first so music doesn't jump up between them. */
  private fun lowerOthers(app: Context) {
    val before = others
    others = if (isRinging) LowerOthers.during(app, AUTO_SILENCE_MS + 5_000L) else null
    before?.release()
  }

  /** Pure: how much of the alarm volume plays [sinceMs] into the ring; [ducked] while another sound needs to be heard. */
  internal fun gain(sinceMs: Long, ducked: Boolean = false): Float =
      (START_GAIN + (1f - START_GAIN) * sinceMs / RAMP_MS).coerceIn(START_GAIN, 1f) * if (ducked) DUCK_GAIN else 1f

  /** Lowers a ringing alarm for [forMs], so a doorbell, timer or call on the same stream is heard. Never silences it. */
  fun duck(forMs: Long) {
    duckedUntilMs = maxOf(duckedUntilMs, MonotonicMs.now() + forMs)
    if (isRinging) handler.post { applyGain() }
  }

  /**
   * A loud household call lifts the alarm stream to its maximum: [share] keeps the alarm at the level the person chose
   * for it meanwhile ([AnnouncementVolume.chosenShare]); 1 when the stream is back.
   */
  fun holdToChosen(share: Float) {
    chosenShare = share.coerceIn(0f, 1f)
    if (!isRinging) return
    if (Looper.myLooper() == Looper.getMainLooper()) applyGain() else handler.post { applyGain() }
  }

  /** Pure: what reaches the player. Never more than [share], whatever the ramp or a dip says. */
  internal fun level(sinceMs: Long, ducked: Boolean, share: Float): Float = gain(sinceMs, ducked) * share

  /** Sets the volume for this moment and looks again while it still has to change. */
  private fun applyGain() {
    gainStep?.let(handler::removeCallbacks)
    gainStep = null
    if (!isRinging) return
    val now = MonotonicMs.now()
    val ducked = now < duckedUntilMs
    val level = level(now - startedMs, ducked, chosenShare)
    runCatching { track?.setVolume(level) }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) runCatching { fallback?.volume = level }
    if (gain(now - startedMs, ducked) < 1f) gainStep = Runnable { applyGain() }.also { handler.postDelayed(it, RAMP_STEP_MS) }
  }

  /** Soft synthesized bell chime, hardware-looped with a built-in pause between phrases. */
  private fun startChime(): Boolean {
    val samples = buildChime()
    if (samples.isEmpty()) return false
    val bytes = samples.size * 2

    val attrs =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    val format =
        AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

    @Suppress("DEPRECATION")
    val t =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        else
            AudioTrack(
                AudioManager.STREAM_ALARM,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bytes,
                AudioTrack.MODE_STATIC,
            )

    // Only a complete buffer with an accepted loop can replace the fallback sound.
    if (t.write(samples, 0, samples.size) != samples.size ||
        t.setLoopPoints(0, samples.size, -1) != AudioTrack.SUCCESS) {
      runCatching { t.release() }
      return false
    }
    runCatching { t.setVolume(level(0L, ducked = false, chosenShare)) }
    t.play()
    track = t
    return true
  }

  /** A gentle alarm ringtone, used only if PCM synthesis is unavailable on the device. */
  private fun startFallback(app: Context) {
    val uri =
        RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_NOTIFICATION)
            ?: RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_ALARM)
            ?: return
    fallback =
        RingtoneManager.getRingtone(app, uri)?.apply {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            audioAttributes =
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
          }
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isLooping = true
          play()
        }
  }

  /** Builds one phrase: three soft bell notes (A4 → C#5 → E5) then a short rest, as 16-bit PCM. */
  private fun buildChime(): ShortArray {
    val notes = doubleArrayOf(440.0, 554.37, 659.25)
    val noteSeconds = 0.34
    val restSeconds = 1.3
    val noteLen = (SAMPLE_RATE * noteSeconds).toInt()
    val restLen = (SAMPLE_RATE * restSeconds).toInt()
    val buf = ShortArray(noteLen * notes.size + restLen)
    var i = 0
    for (freq in notes) {
      for (n in 0 until noteLen) {
        val t = n.toDouble() / SAMPLE_RATE
        // Gentle pluck: fast soft attack, slow decay; a quiet 2nd harmonic adds bell shimmer.
        val env = (1.0 - exp(-30.0 * t)) * exp(-3.2 * t)
        val wave = sin(2 * PI * freq * t) * 0.62 + sin(2 * PI * 2 * freq * t) * 0.18
        val v = (wave * env * 0.5 * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767)
        buf[i++] = v.toShort()
      }
    }
    return buf
  }

  fun stop(context: Context) {
    handler.removeCallbacksAndMessages(null)
    runCatching {
      track?.let {
        it.pause()
        it.flush()
        it.stop()
        it.release()
      }
    }
    track = null
    runCatching { fallback?.stop() }
    fallback = null
    runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
    wakeLock = null
    others?.release()
    others = null
  }
}
