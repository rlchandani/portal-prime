/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The adaptive digital pre-gain in front of the wake frontend. It replaces a fixed ×32 that clipped every normal or
 * loud voice solid. On Family, the raw input at rest is about -56 dBFS. A shout from across the room peaks at about
 * 7300, and ×32 of that is 230 000.
 *
 * Each 10 ms block measures its own peak. When that peak at the current gain would pass [TARGET_PEAK], the gain falls
 * by at most [ATTACK_STEP] per block (-1 dB). It then holds for [HOLD_BLOCKS] (2 s, so "Hey" and "Jarvis" are heard
 * at one level) from the last block that lowered it, and rises by [RELEASE_STEP] per block (+3 dB/s) back to
 * [MAX_GAIN] (now capped at ×16, see that constant). Far, soft speech keeps the full ceiling the far-field mic needs.
 *
 * The change is gradual on purpose. The frontend's noise estimate follows the signal slowly, so a gain that jumps
 * 20 dB within one block probably leaves that estimate above the speech (likely, not proven). At the 0.85 cutoff on
 * Family, 68 attempts woke 31 times with the fixed ×32, 33 times with an instant-attack variant and 41 times with
 * this one (WakeAgcTest).
 *
 * The state is immutable. The samples are gained in place, like the rest of the capture loop.
 */
internal data class WakeAgc(val gain: Float = MAX_GAIN, val holdBlocks: Int = 0) {
  /** Gain the little-endian int16 bytes [offset] until [offset] + [length] of [pcm]; returns the next state. */
  fun apply(pcm: ByteArray, offset: Int, length: Int): WakeAgc {
    val peak = peakOf(pcm, offset, length)
    val fit = if (peak == 0) MAX_GAIN else (TARGET_PEAK.toFloat() / peak).coerceIn(MIN_GAIN, MAX_GAIN)
    val next = when {
      fit < gain -> WakeAgc(max(fit, gain * ATTACK_STEP), HOLD_BLOCKS)
      holdBlocks > 0 -> WakeAgc(gain, holdBlocks - 1)
      else -> WakeAgc(min(gain * RELEASE_STEP, MAX_GAIN), 0)
    }
    scale(pcm, offset, length, next.gain)
    return next
  }

  companion object {
    /** The frontend's 10 ms step at 16 kHz. */
    const val BLOCK_SAMPLES = 160
    /** About -6 dBFS. */
    const val TARGET_PEAK = 16_000
    /**
     * The ceiling the adaptive pre-gain may reach, capped well below the original ×32. Family's live logs showed the
     * wake model false-fires on quiet ambient conversation that the old ×32 ceiling amplified wildly: the false fires
     * clustered at gain ≈7–32 on near-silent input. Capping the ceiling means the model simply never sees ambient
     * amplified that hard — an orthogonal, upstream complement to [WakeFireGate], which rejects any fire that still
     * squeaks through at high gain.
     *
     * ×16 keeps +24 dB of far-field lift (only 6 dB below the old ×32, so most of the measured far-field recall is
     * retained) while halving the worst-case amplification of a resting room (≈-56 dBFS → ≈-32 dBFS into the model,
     * instead of ≈-26). It stays far above [WakeFireGate.MAX_FIRE_GAIN] (5×), so the cap never masks or conflicts with
     * the gate — the gate remains the primary, data-tuned defence and this is pure headroom reduction. On-device
     * tuning may lower it further (toward 8–12×) once the gate is confirmed not to cost real wakes; the owner's real
     * wakes sit at ≈1.0–1.4× and are unaffected by any cap in this range.
     */
    const val MAX_GAIN = 16f
    const val MIN_GAIN = 1f
    /** -1 dB per 10 ms. */
    const val ATTACK_STEP = 0.89f
    /** 2 s. */
    const val HOLD_BLOCKS = 200
    /** +0.03 dB per 10 ms (3 dB/s). */
    const val RELEASE_STEP = 1.0035f

    private const val BYTE = 0xFF

    private fun peakOf(pcm: ByteArray, offset: Int, length: Int): Int {
      var peak = 0
      var i = offset
      while (i + 1 < offset + length) {
        val v = abs((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and BYTE))
        if (v > peak) peak = v
        i += 2
      }
      return peak
    }

    private fun scale(pcm: ByteArray, offset: Int, length: Int, gain: Float) {
      var i = offset
      while (i + 1 < offset + length) {
        val sample = (pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and BYTE)
        val gained = (sample * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        pcm[i] = gained.toByte()
        pcm[i + 1] = (gained shr 8).toByte()
        i += 2
      }
    }
  }
}
