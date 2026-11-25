/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * The Slaney-style mel filter bank used by the stage-2 wake [WakeVerifier], a double-precision port of
 * `librosa.filters.mel(sr, n_fft, n_mels, fmin=0, fmax=sr/2, htk=False, norm='slaney')`: linear-below-1kHz /
 * log-above mel scale (Auditory Toolbox), triangular filters, area ("slaney") normalisation. Weights are built once
 * at construction for the [nFft]/[nMels] of the verifier and applied to a power spectrum. Pure, immutable after init.
 */
internal class VerifierMel(sr: Int, nFft: Int, private val nMels: Int) {
  private val bins = nFft / 2 + 1
  // weights[mel][fftBin]
  private val weights = Array(nMels) { DoubleArray(bins) }

  init {
    val fMax = sr / 2.0
    val fMin = 0.0
    val fftFreqs = DoubleArray(bins) { it * (sr.toDouble() / 2.0) / (bins - 1) } // linspace(0, sr/2, bins)
    // n_mels + 2 mel band edges, uniformly spaced on the mel axis, back to Hz.
    val melF = DoubleArray(nMels + 2)
    val minMel = hzToMel(fMin)
    val maxMel = hzToMel(fMax)
    for (i in 0 until nMels + 2) {
      val mel = minMel + (maxMel - minMel) * i / (nMels + 2 - 1)
      melF[i] = melToHz(mel)
    }
    val fdiff = DoubleArray(nMels + 1) { melF[it + 1] - melF[it] }
    for (i in 0 until nMels) {
      val enorm = 2.0 / (melF[i + 2] - melF[i]) // Slaney area normalisation
      for (b in 0 until bins) {
        val lower = -(melF[i] - fftFreqs[b]) / fdiff[i]
        val upper = (melF[i + 2] - fftFreqs[b]) / fdiff[i + 1]
        val w = minOf(lower, upper)
        weights[i][b] = (if (w > 0.0) w else 0.0) * enorm
      }
    }
  }

  /** Project a [power] spectrum (length [bins]) onto the [nMels] mel channels, into [out] (length [nMels]). */
  fun apply(power: DoubleArray, out: DoubleArray) {
    for (i in 0 until nMels) {
      var acc = 0.0
      val w = weights[i]
      for (b in power.indices) acc += w[b] * power[b]
      out[i] = acc
    }
  }

  companion object {
    private const val F_SP = 200.0 / 3.0
    private const val MIN_LOG_HZ = 1000.0
    private val MIN_LOG_MEL = MIN_LOG_HZ / F_SP
    private val LOGSTEP = ln(6.4) / 27.0

    fun hzToMel(hz: Double): Double =
        if (hz >= MIN_LOG_HZ) MIN_LOG_MEL + ln(hz / MIN_LOG_HZ) / LOGSTEP else hz / F_SP

    fun melToHz(mel: Double): Double =
        if (mel >= MIN_LOG_MEL) MIN_LOG_HZ * exp(LOGSTEP * (mel - MIN_LOG_MEL)) else F_SP * mel
  }
}

/** Orthonormal DCT-II (`scipy.fft.dct(type=2, norm='ortho')`), as used by `librosa.feature.mfcc`. */
internal object VerifierDct {
  /**
   * DCT-II of [x] (length N) along its axis, returning the first [nOut] orthonormal coefficients.
   * Bases are not cached across calls; [WakeVerifier] runs this once per fire over ~151 frames.
   */
  fun forward(x: DoubleArray, nOut: Int): DoubleArray {
    val n = x.size
    val out = DoubleArray(nOut)
    for (k in 0 until nOut) {
      var acc = 0.0
      for (i in 0 until n) acc += x[i] * cos(Math.PI * (2 * i + 1) * k / (2.0 * n))
      val scale = if (k == 0) sqrt(1.0 / n) else sqrt(2.0 / n)
      out[k] = scale * acc
    }
    return out
  }
}
