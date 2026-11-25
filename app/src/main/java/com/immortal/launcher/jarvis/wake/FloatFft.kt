/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A small double-precision floating-point DFT for the stage-2 wake [WakeVerifier]'s librosa-parity feature pipeline
 * ([VerifierFeatures]). The microWakeWord frontend's [MicroFft] is a fixed-point int16 FFT and cannot be reused here:
 * the verifier was trained on librosa's float melspectrogram / spectral features, so the on-device port needs a real
 * float transform that matches `numpy.fft` closely. The app ships no float FFT library and builds no NDK, so this is
 * a self-contained original implementation of two public-domain algorithms:
 *
 *  - an iterative radix-2 Cooley-Tukey FFT for power-of-two lengths (used directly for the n_fft=2048 spectral
 *    features, and as the engine inside Bluestein below);
 *  - Bluestein's chirp-z transform for arbitrary lengths, which is how the n_fft=400 (= 2^4 * 5^2, not a power of
 *    two) melspectrogram FFT is computed exactly as a DFT.
 *
 * Verified against `numpy.fft` to < 1e-11 and, end to end, against librosa golden fixtures (see VerifierFeaturesTest).
 * Not thread-safe: one capture thread owns an instance (it reuses scratch arrays), matching [MicroFft].
 */
internal class FloatFft(private val n: Int) {
  private val isPow2 = n > 0 && (n and (n - 1)) == 0

  // --- power-of-two engine scratch (size n) ---
  private val pr = DoubleArray(if (isPow2) n else 0)
  private val pi = DoubleArray(if (isPow2) n else 0)

  // --- Bluestein precompute (only when n is not a power of two) ---
  private val m: Int = if (isPow2) 0 else run { var x = 1; while (x < 2 * n - 1) x = x shl 1; x }
  private val chirpR = DoubleArray(if (isPow2) 0 else n)
  private val chirpI = DoubleArray(if (isPow2) 0 else n)
  private val kernelR = DoubleArray(m)
  private val kernelI = DoubleArray(m)
  private val aR = DoubleArray(m)
  private val aI = DoubleArray(m)
  private val cR = DoubleArray(m)
  private val cI = DoubleArray(m)

  init {
    require(n >= 2) { "FFT length must be >= 2" }
    if (!isPow2) {
      for (k in 0 until n) {
        // w[k] = exp(-i * pi * k^2 / n); use k^2 mod 2n to keep the angle precise for large k.
        val ang = PI * ((k.toLong() * k) % (2L * n)).toDouble() / n
        chirpR[k] = cos(ang)
        chirpI[k] = -sin(ang)
      }
      // kernel b[k] = conj(w[k]) spread symmetrically, then its forward FFT, precomputed once.
      kernelR[0] = chirpR[0]
      kernelI[0] = -chirpI[0]
      for (k in 1 until n) {
        kernelR[k] = chirpR[k]; kernelI[k] = -chirpI[k]
        kernelR[m - k] = chirpR[k]; kernelI[m - k] = -chirpI[k]
      }
      fft2(kernelR, kernelI, inverse = false)
    }
  }

  /**
   * Real FFT of [frame] (length [n]): writes bins `0..n/2` into [outRe]/[outIm] (each length >= n/2 + 1).
   */
  fun rfft(frame: DoubleArray, outRe: DoubleArray, outIm: DoubleArray) {
    require(frame.size == n)
    val bins = n / 2 + 1
    if (isPow2) {
      System.arraycopy(frame, 0, pr, 0, n)
      java.util.Arrays.fill(pi, 0.0)
      fft2(pr, pi, inverse = false)
      for (k in 0 until bins) { outRe[k] = pr[k]; outIm[k] = pi[k] }
      return
    }
    // Bluestein: a[k] = x[k] * w[k], zero-padded to m; convolve with the kernel; multiply by w[k] again.
    java.util.Arrays.fill(aR, 0.0); java.util.Arrays.fill(aI, 0.0)
    for (k in 0 until n) {
      aR[k] = frame[k] * chirpR[k]
      aI[k] = frame[k] * chirpI[k]
    }
    fft2(aR, aI, inverse = false)
    for (i in 0 until m) {
      val re = aR[i] * kernelR[i] - aI[i] * kernelI[i]
      val im = aR[i] * kernelI[i] + aI[i] * kernelR[i]
      cR[i] = re; cI[i] = im
    }
    fft2(cR, cI, inverse = true)
    for (k in 0 until bins) {
      val rr = cR[k] / m
      val ii = cI[k] / m
      outRe[k] = rr * chirpR[k] - ii * chirpI[k]
      outIm[k] = rr * chirpI[k] + ii * chirpR[k]
    }
  }

  /** In-place iterative radix-2 FFT. [re]/[im] length must be a power of two. */
  private fun fft2(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
    val size = re.size
    // bit-reversal permutation
    var j = 0
    for (i in 1 until size) {
      var bit = size shr 1
      while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
      j = j or bit
      if (i < j) {
        var t = re[i]; re[i] = re[j]; re[j] = t
        t = im[i]; im[i] = im[j]; im[j] = t
      }
    }
    var len = 2
    while (len <= size) {
      val ang = (if (inverse) 2.0 else -2.0) * PI / len
      val wr = cos(ang)
      val wi = sin(ang)
      val half = len shr 1
      var i = 0
      while (i < size) {
        var curR = 1.0
        var curI = 0.0
        for (k in 0 until half) {
          val a = i + k
          val b = a + half
          val vr = re[b] * curR - im[b] * curI
          val vi = re[b] * curI + im[b] * curR
          val ur = re[a]
          val ui = im[a]
          re[a] = ur + vr; im[a] = ui + vi
          re[b] = ur - vr; im[b] = ui - vi
          val ncr = curR * wr - curI * wi
          curI = curR * wi + curI * wr
          curR = ncr
        }
        i += len
      }
      len = len shl 1
    }
  }
}
