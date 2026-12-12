/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * On-device enrollment of one person from [TAKES] spoken "Hey Jarvis" takes, the pipeline the acceptance test
 * (tools/wake/check_ondevice_enrollment.py, via speaker_ondevice.py) proved no worse than the pre-registered prototype:
 *
 *  1. each take is raw 16 kHz mono from `VOICE_RECOGNITION` (the wake engine's own source, via WakeCaptureSession);
 *  2. stage 1 (the bundled livekit model, from its warmed-up state) runs over it in 80 ms steps; the peak is the first
 *     maximum step; the window is the 1.5 s ending at that step's last sample — the live engine's peak window;
 *  3. a take whose window is [SILENT_DBFS] quiet, or whose stage-1 peak stays below [STAGE1_MIN_PEAK], is refused and
 *     the person is asked again;
 *  4. each accepted window is padded ([SpeakerAugment]) and embedded; the rows are ordered as spk.py's (5 clean, then
 *     snr10 / far10 per take).
 * Pure: stage 1 and the embedder are passed in, so the rules are JVM-tested without models.
 */
internal object SpeakerEnroll {
  const val TAKES = 5
  const val STAGE1_MIN_PEAK = 0.30f
  const val SILENT_DBFS = -60.0
  /** How long one take records: the phrase plus the 1.5 s the window needs before stage 1's peak. */
  const val TAKE_MS = 4_000L

  /** What one take turned out to be. */
  sealed interface Take {
    /** Usable: the [window] that is enrolled (≤ 1.5 s, ending at stage 1's peak) and that [peak]. */
    data class Accepted(val window: FloatArray, val peak: Float) : Take {
      override fun equals(other: Any?) = other is Accepted && other.peak == peak && other.window.contentEquals(window)
      override fun hashCode() = 31 * peak.hashCode() + window.contentHashCode()
    }

    /** Stage 1 never got to [STAGE1_MIN_PEAK]: it wasn't "Hey Jarvis" (or was cut off). */
    data class NotHeard(val peak: Float) : Take

    /** Nothing above [SILENT_DBFS] around the peak. */
    data object Silent : Take

    /** Shorter than one 80 ms step. */
    data object TooShort : Take
  }

  /** Judge one take of [samples] in [-1, 1]; [stage1] scores consecutive 80 ms steps from a fresh warmed-up state. */
  fun judge(samples: FloatArray, stage1: (FloatArray) -> Float): Take {
    val step = LiveKitScorer.FRAME_SAMPLES
    val steps = samples.size / step
    if (steps == 0) return Take.TooShort
    var best = -1f
    var bestStep = 0
    for (i in 0 until steps) {
      val s = stage1(samples.copyOfRange(i * step, (i + 1) * step))
      if (s > best) { best = s; bestStep = i }
    }
    val end = (bestStep + 1) * step
    val window = samples.copyOfRange(maxOf(0, end - SpeakerVerifier.WINDOW_SAMPLES), end)
    if (dbfs(window) < SILENT_DBFS) return Take.Silent
    if (best < STAGE1_MIN_PEAK) return Take.NotHeard(best)
    return Take.Accepted(window, best)
  }

  /** The padded explicit enrollment rows of [windows] (exactly [TAKES]), each embedded by [embed]. */
  fun rows(windows: List<FloatArray>, noise: List<FloatArray>, embed: (FloatArray) -> FloatArray): List<FloatArray> {
    require(windows.size == TAKES) { "need $TAKES takes, have ${windows.size}" }
    val copies = windows.mapIndexed { k, w -> SpeakerAugment.augment(w, k, noise) }
    return copies.map { embed(it[0]) } + copies.flatMap { c -> c.drop(1).map(embed) }
  }

  /** RMS level of [x] in dBFS (full scale 1.0). */
  fun dbfs(x: FloatArray): Double {
    if (x.isEmpty()) return Double.NEGATIVE_INFINITY
    var acc = 0.0
    for (v in x) acc += v.toDouble() * v
    return 20 * log10(sqrt(acc / x.size) + 1e-12)
  }

  /** Little-endian int16 PCM bytes (WakeCaptureSession's output) as samples in [-1, 1]. */
  fun samples(pcm: ByteArray): FloatArray = FloatArray(pcm.size / 2) {
    ((pcm[2 * it].toInt() and 0xFF) or (pcm[2 * it + 1].toInt() shl 8)).toShort() / 32768f
  }
}
