/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Procedurally-synthesized ambient soundscapes for the screensaver. Everything is
 * generated on the fly into an [AudioTrack] in streaming mode — no audio assets are
 * bundled and nothing is streamed over the network, so it works fully offline on the
 * Portal and adds nothing to the APK size.
 *
 * The palette is built from coloured noise put through proper filters and envelopes:
 *  - white/pink/brown noise directly;
 *  - rain      = high band wash + a stream of soft band-passed droplets over a low bed;
 *  - ocean     = filtered brown swell with surf hiss that rises on each wave crest;
 *  - fireplace = warm low rumble with band-limited crackle bursts.
 *
 * Output is stereo: slow elements (swell, rumble) are shared, the bright detail
 * (hiss, droplets, crackle) is decorrelated per channel for natural width. A soft
 * tanh limiter replaces hard clipping so nothing rasps.
 *
 * One instance plays one soundscape; call [stop] to release. Not thread-safe across
 * concurrent [start]/[stop] from different threads — drive it from one owner.
 */
class SoundscapePlayer {
  private val TAG = "ImmortalSound"
  private val SAMPLE_RATE = 44100

  private class Run {
    @Volatile var running = true
    var thread: Thread? = null
    var track: AudioTrack? = null
  }
  private var current: Run? = null

  /** Start playing [soundscape] (a `ScreensaverConfig.SOUND_*`) at [volume] (0..100).
   * No-op for SOUND_OFF or an unknown id. Safe to call when already stopped. */
  fun start(soundscape: String, volume: Int) {
    if (soundscape == ScreensaverConfig.SOUND_OFF) return
    stop()
    val gain = (volume.coerceIn(0, 100) / 100f)
    if (gain <= 0f) return
    val run = Run()
    current = run
    run.thread = Thread { runCatching { render(run, soundscape, gain) }.onFailure { Log.w(TAG, "render stopped", it) } }
        .also { it.isDaemon = true; it.start() }
  }

  /** Stop playback and release the track. Idempotent. */
  fun stop() {
    val run = current ?: return
    current = null
    synchronized(run) { run.running = false }
    run.thread?.let { runCatching { it.join(500) } }
    close(run)
  }

  private fun close(run: Run) {
    val track = synchronized(run) {
      run.running = false
      run.track.also { run.track = null }
    }
    track?.let { t -> runCatching { t.stop() }; runCatching { t.release() } }
  }

  private fun render(run: Run, soundscape: String, gain: Float) {
    val minBuf = AudioTrack.getMinBufferSize(
        SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
    val bufFrames = (SAMPLE_RATE / 10) // ~100 ms chunks
    val t = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build())
        .setBufferSizeInBytes(maxOf(minBuf, bufFrames * 4))
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
    try {
      // A late allocation belongs to this run even after stop's bounded join.
      val active = synchronized(run) {
        run.track = t
        run.running
      }
      if (!active) return
      t.play()

      val gen = SoundscapeGenerator(soundscape, SAMPLE_RATE, Random(System.nanoTime()))
      val out = ShortArray(bufFrames * 2) // interleaved stereo
      val lr = FloatArray(2)
      // Slow fade-in (~0.4 s) so starting the screensaver doesn't pop.
      var fade = 0f
      val fadeStep = 1f / (SAMPLE_RATE * 0.4f)
      while (run.running) {
        for (i in 0 until bufFrames) {
          gen.next(lr)
          if (fade < 1f) fade = (fade + fadeStep).coerceAtMost(1f)
          // tanh soft-clip keeps peaks musical instead of rasping at the rails.
          out[i * 2] = toPcm(tanh(lr[0] * gain * fade))
          out[i * 2 + 1] = toPcm(tanh(lr[1] * gain * fade))
        }
        val n = t.write(out, 0, out.size)
        if (n < 0) break
      }
    } finally {
      close(run)
    }
  }

  private fun toPcm(s: Float): Short = (s.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
}
