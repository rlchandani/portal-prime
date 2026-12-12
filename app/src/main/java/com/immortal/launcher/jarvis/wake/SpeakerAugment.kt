/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The padded enrollment of the validated prototype (PREREG "asnorm_aug"): every enrollment window is kept as its clean,
 * 10 dB SNR and far-field 10 dB copies. Mirrors tools/wake/speaker_ondevice.py `augment` line for line (golden:
 * SpeakerAugmentTest), which in turn follows wake-research stage3 build_segments.py `rir` / `degrade`:
 *
 *  - background: the bundled public DiPCo U02 excerpt ([SpeakerAssets.noise], CDLA-Permissive-1.0), slot s using
 *    windows 2j and 2j + 1 (j = s mod 5) where the prototype drew a random window of the same sessions;
 *  - room: a synthetic exponential-decay RIR (RT60 U(0.25, 0.7) s, DRR U(-3, 6) dB) drawn from [Rng] seeded
 *    [SEED] + s, so the device and the Python check draw identical rooms. No recorded RIR, no household audio;
 *  - SNR against the active (non-silent) speech RMS; the mix keeps the window's length, peak-limited to 0.99.
 * Slots 0..4 are the five explicit takes; an implicit wake uses slot 5 + its running count. Pure; double precision.
 */
internal object SpeakerAugment {
  const val SEED = 20261212L
  const val SNR_DB = 10.0
  const val COPIES = 3
  private const val SR = 16_000
  private const val FRAME = 400
  private const val PEAK_LIMIT = 0.99
  private const val TAKES = 5

  /** SplitMix64 (Steele, Lea & Flood 2014): tiny and bit-reproducible in Python (speaker_ondevice.SplitMix64). */
  class Rng(seed: Long) {
    private var state = seed

    fun nextLong(): Long {
      state += -0x61c8864680b583ebL // 0x9E3779B97F4A7C15
      var z = state
      z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L // 0xBF58476D1CE4E5B9
      z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L // 0x94D049BB133111EB
      return z xor (z ushr 31)
    }

    /** [0, 1) with 53 random bits. */
    fun uniform(): Double = (nextLong() ushr 11) * (1.0 / (1L shl 53))

    /** Box-Muller, one normal per two uniforms (the cosine branch). StrictMath: fdlibm, as close to libm as Java gets. */
    fun normal(): Double {
      val u1 = uniform()
      val u2 = uniform()
      return StrictMath.sqrt(-2.0 * StrictMath.log(1.0 - u1)) * StrictMath.cos(2.0 * Math.PI * u2)
    }
  }

  /** build_segments.py `rir`: exponential-decay noise tail (first 3 ms silent), unit energy, scaled by DRR, plus 1 at 0. */
  fun rir(rng: Rng): DoubleArray {
    val rt60 = 0.25 + 0.45 * rng.uniform()
    val drrDb = -3.0 + 9.0 * rng.uniform()
    val n = (SR * rt60 * 1.2).toInt()
    val tail = DoubleArray(n) { rng.normal() * StrictMath.exp(-6.9 * (it.toDouble() / SR) / rt60) }
    for (i in 0 until minOf(n, (0.003 * SR).toInt())) tail[i] = 0.0
    var energy = 0.0
    for (v in tail) energy += v * v
    val scale = StrictMath.pow(10.0, -drrDb / 20) / sqrt(energy)
    return DoubleArray(n) { tail[it] * scale }.also { it[0] += 1.0 }
  }

  fun rms(x: DoubleArray): Double {
    var acc = 0.0
    for (v in x) acc += v * v
    return sqrt(acc / x.size)
  }

  /** build_segments.py `active_rms`: RMS over 25 ms frames within 30 dB of the loudest. */
  fun activeRms(x: DoubleArray): Double {
    val frames = x.size / FRAME
    if (frames == 0) return sqrt(x.sumOf { it * it } / x.size + 1e-12)
    val e = DoubleArray(frames) { f ->
      var acc = 0.0
      for (i in f * FRAME until (f + 1) * FRAME) acc += x[i] * x[i]
      acc / FRAME + 1e-12
    }
    val floor = e.max() * 1e-3
    var sum = 0.0
    var count = 0
    for (v in e) if (v > floor) { sum += v; count++ }
    return sqrt(sum / count)
  }

  /** Speech scaled so its active RMS sits [snrDb] above the noise RMS, added to the noise, peak-limited. */
  fun mixAtSnr(speech: DoubleArray, noise: FloatArray, snrDb: Double = SNR_DB): DoubleArray {
    require(noise.size >= speech.size) { "noise window shorter than the speech" }
    val nz = DoubleArray(speech.size) { noise[it].toDouble() }
    val gain = rms(nz) * StrictMath.pow(10.0, snrDb / 20) / activeRms(speech)
    val mix = DoubleArray(speech.size) { nz[it] + speech[it] * gain }
    var peak = 0.0
    for (v in mix) peak = maxOf(peak, abs(v))
    if (peak > PEAK_LIMIT) { val s = PEAK_LIMIT / peak; for (i in mix.indices) mix[i] *= s }
    return mix
  }

  /** Causal convolution truncated to [x]'s length (`np.convolve(x, h)[:len(x)]`). Direct form, ~2e8 MACs worst case. */
  fun reverb(x: DoubleArray, h: DoubleArray): DoubleArray = DoubleArray(x.size) { n ->
    var acc = 0.0
    val kMax = minOf(n, h.size - 1)
    for (k in 0..kMax) acc += h[k] * x[n - k]
    acc
  }

  /** The (clean, snr10, far10) copies of [window] (samples in [-1, 1]) for padding [slot], as float. */
  fun augment(window: FloatArray, slot: Int, noise: List<FloatArray>): List<FloatArray> {
    require(window.isNotEmpty()) { "empty window" }
    require(slot >= 0) { "slot must be non-negative" }
    require(noise.size >= 2 * TAKES) { "need ${2 * TAKES} noise windows, have ${noise.size}" }
    val x = DoubleArray(window.size) { window[it].toDouble() }
    val rng = Rng(SEED + slot)
    val j = slot % TAKES
    val snr = mixAtSnr(x, noise[2 * j])
    val far = mixAtSnr(reverb(x, rir(rng)), noise[2 * j + 1])
    return listOf(window.copyOf(), toFloat(snr), toFloat(far))
  }

  private fun toFloat(x: DoubleArray) = FloatArray(x.size) { x[it].toFloat() }
}
