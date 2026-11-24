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
 * A cheap voice-activity check over the *command* audio captured after a wake, so a bare "Hey Jarvis" with only
 * silence/room noise behind it is not forwarded to Jarvis (Gemini would otherwise transcribe ~880 ms of noise into a
 * nonsense word and answer it). It never looks at the wake-word segment itself — only at [commandStart, len) — so the
 * wake word can never read as a command.
 *
 * Each 20 ms frame is "voiced" when it is loud enough (RMS at or above [SPEECH_RMS_DBFS]) AND its zero-crossing rate
 * sits in a speech-like band ([MIN_ZCR]..[MAX_ZCR], which rejects a DC-biased/constant frame and pathological
 * high-frequency hiss). Real command speech spoken right after the wake sits around -20…-30 dBFS (see [WakeFireGate]),
 * far above the floor, so the one-breath "Jarvis, what's the weather" case always passes; quiet room noise sits below
 * -45 dBFS and is rejected. The thresholds are deliberately permissive toward recall (never drop a real command) and
 * are named constants for on-device tuning.
 *
 * Pure and immutable: no Android types, no I/O, no state. Operates on raw 16 kHz mono 16-bit little-endian PCM, the
 * [NogapPlan] format. JVM-tested ([NogapVadTest]).
 */
internal object NogapVad {
  /** The analysis frame, in samples: 20 ms at 16 kHz. Short enough to localise the command onset/tail. */
  const val FRAME_SAMPLES = 320
  const val FRAME_BYTES = FRAME_SAMPLES * 2

  /** Frames quieter than this (dBFS) are silence/room noise, not speech. Real wakes/commands sit near -20…-30 dBFS. */
  const val SPEECH_RMS_DBFS = -45.0

  /** The zero-crossing floor: below it a frame is a DC offset or a near-constant tone, not speech. */
  const val MIN_ZCR = 0.01

  /** The zero-crossing ceiling: above it a frame is high-frequency hiss/noise; speech (fricatives included) stays under. */
  const val MAX_ZCR = 0.75

  /** How many *contiguous* voiced frames count as real speech (60 ms): rejects a single click or pop. */
  const val MIN_SPEECH_FRAMES = 3

  /** Audio kept before the command onset (160 ms), so the first phoneme is never clipped. */
  const val LEAD_PAD_FRAMES = 8

  /** Audio kept after the command tail (160 ms), a natural ending; the rest of the bridge silence is dropped. */
  const val TRAIL_PAD_FRAMES = 8

  private const val FULL_SCALE = 32768.0

  /** The byte range of [pcm] to forward. [isEmpty] means the command region held no speech (a bare wake word). */
  data class Window(val start: Int, val end: Int) {
    val isEmpty: Boolean get() = start >= end
  }

  /**
   * Find the command speech in [pcm] over `[commandStart, len)` (the wake-word segment `[0, commandStart)` is ignored)
   * and return the frame-aligned byte range to forward, padded by [LEAD_PAD_FRAMES]/[TRAIL_PAD_FRAMES]. Returns an
   * empty [Window] when there is no run of at least [MIN_SPEECH_FRAMES] voiced frames.
   */
  fun commandWindow(pcm: ByteArray, len: Int, commandStart: Int): Window {
    val end = len.coerceIn(0, pcm.size)
    val from = commandStart.coerceIn(0, end)
    var run = 0
    var firstSpeechStart = -1
    var lastVoicedEnd = -1
    var offset = from
    while (offset + FRAME_BYTES <= end) {
      if (voiced(pcm, offset)) {
        run++
        lastVoicedEnd = offset + FRAME_BYTES
        if (run >= MIN_SPEECH_FRAMES && firstSpeechStart < 0) {
          firstSpeechStart = offset - (MIN_SPEECH_FRAMES - 1) * FRAME_BYTES
        }
      } else {
        run = 0
      }
      offset += FRAME_BYTES
    }
    if (firstSpeechStart < 0) return Window(0, 0)
    val start = (firstSpeechStart - LEAD_PAD_FRAMES * FRAME_BYTES).coerceAtLeast(0)
    val padded = (lastVoicedEnd + TRAIL_PAD_FRAMES * FRAME_BYTES).coerceAtMost(end)
    return Window(start, padded)
  }

  /** True when the 20 ms frame at [offset] is loud enough and spectrally speech-like. */
  private fun voiced(pcm: ByteArray, offset: Int): Boolean {
    var sumSquares = 0.0
    var crossings = 0
    var prev = 0
    for (i in 0 until FRAME_SAMPLES) {
      val lo = pcm[offset + 2 * i].toInt() and 0xFF
      val hi = pcm[offset + 2 * i + 1].toInt() // signed high byte
      val sample = (hi shl 8) or lo
      sumSquares += (sample * sample).toDouble()
      if (i > 0 && (sample >= 0) != (prev >= 0)) crossings++
      prev = sample
    }
    val rms = sqrt(sumSquares / FRAME_SAMPLES)
    if (rms <= 0.0) return false
    val dbfs = 20.0 * log10(rms / FULL_SCALE)
    if (dbfs < SPEECH_RMS_DBFS) return false
    val zcr = crossings.toDouble() / (FRAME_SAMPLES - 1)
    return zcr in MIN_ZCR..MAX_ZCR
  }
}
