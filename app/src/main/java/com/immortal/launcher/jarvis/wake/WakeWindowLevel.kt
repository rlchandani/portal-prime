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
 * A trailing, windowed RMS of the raw (pre-AGC) input, used by [WakeFireGate] to tell a genuinely loud/close wake
 * from quiet ambient that [WakeAgc] merely amplified. Unlike [WakeLevel] (which accumulates a whole session's first
 * second for one diagnostic line), this keeps only the last [maxFrames] fed frames — sized to the model's detection
 * window — so the energy it reports is the energy *at the moment of a trigger*, not the whole session.
 *
 * Each fed chunk is folded into one immutable [Frame] (sample count + sum of squares); the oldest frames fall off
 * once the window is full. The RMS is over whatever frames remain. Feed raw 16-bit little-endian PCM BEFORE any
 * pre-gain, exactly as the detector does one frame (one 30 ms read) at a time.
 *
 * Immutable and pure (no Android types, no I/O), so it is JVM-tested ([WakeWindowLevelTest]). It follows the capture
 * loop's established immutable-with-reassignment pattern (`level = level.add(...)`), like [WakeAgc] and [WakeScore].
 */
internal data class WakeWindowLevel(
    val maxFrames: Int,
    private val frames: List<Frame> = emptyList(),
) {
  /** One fed chunk's energy: how many 16-bit samples it held and their sum of squares. */
  data class Frame(val samples: Int, val sumSquares: Double)

  /** The window with the first [length] bytes of [bytes] folded in as one new frame; oldest frames fall off. */
  fun add(bytes: ByteArray, length: Int): WakeWindowLevel {
    var sum = 0.0
    var count = 0
    var i = 0
    val end = minOf(length, bytes.size)
    while (i + 1 < end) {
      val v = (bytes[i].toInt() and 0xFF) or (bytes[i + 1].toInt() shl 8)
      sum += v.toDouble() * v
      count++
      i += 2
    }
    if (count == 0) return this
    val cap = maxFrames.coerceAtLeast(1)
    return copy(frames = (frames + Frame(count, sum)).takeLast(cap))
  }

  /** RMS in dBFS over the retained window, or null for digital silence / an empty window. */
  val dbfs: Double? get() {
    val samples = frames.sumOf { it.samples.toLong() }
    val sumSquares = frames.sumOf { it.sumSquares }
    if (samples == 0L || sumSquares == 0.0) return null
    return 20 * log10(sqrt(sumSquares / samples) / FULL_SCALE)
  }

  companion object {
    private const val FULL_SCALE = 32_768.0
  }
}
