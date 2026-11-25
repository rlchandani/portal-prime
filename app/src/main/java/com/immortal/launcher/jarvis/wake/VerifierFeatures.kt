/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * The stage-2 wake [WakeVerifier]'s 109-dimensional feature extractor, a double-precision on-device port of the
 * offline trainer's `feat_window` (wake-train/verifier/train_verifier.py). Over a ~1.5 s / 16 kHz window it
 * RMS-normalises to 0.1 (deliberately gain-invariant — loudness is the stage-1 [WakeFireGate]'s job, not the
 * verifier's), then builds the exact librosa feature stack:
 *
 *   melspectrogram(n_fft=400, hop=160, n_mels=40, power=2.0, periodic Hann, center=True / zero-pad)
 *     -> power_to_db(ref=1, amin=1e-10, top_db=80)
 *     -> MFCC-13 (DCT-II ortho)
 *   spectral_centroid / spectral_rolloff(0.85) / zero_crossing_rate   (n_fft / frame_length = 2048)
 *
 * aggregated as [logmel.mean(40), logmel.std(40), mfcc.mean(13), mfcc.std(13), centroid, rolloff, zcr] = 109, the
 * POST-rms-norm / PRE-standardize vector the verifier's scaler consumes. Validated against librosa golden fixtures
 * (VerifierFeaturesTest). Not thread-safe: reuses scratch buffers; one capture thread owns an instance.
 */
internal class VerifierFeatures(
    private val sr: Int = SR,
    private val nFft: Int = N_FFT,
    private val hop: Int = HOP,
    private val nMels: Int = N_MELS,
    private val nMfcc: Int = N_MFCC,
) {
  private val fftMel = FloatFft(nFft)
  private val fftSpec = FloatFft(SPEC_NFFT)
  private val mel = VerifierMel(sr, nFft, nMels)
  private val hannMel = hann(nFft)
  private val hannSpec = hann(SPEC_NFFT)
  private val specFreqs = DoubleArray(SPEC_NFFT / 2 + 1) { it * (sr.toDouble() / 2.0) / (SPEC_NFFT / 2) }

  /** The 109-dim feature vector for [window] (16 kHz PCM samples in [-1, 1]); see class doc for the layout. */
  fun extract(window: FloatArray): DoubleArray {
    val w = rmsNormalize(window)

    // ---- melspectrogram -> power_to_db -> MFCC ----
    val melBins = nFft / 2 + 1
    val re = DoubleArray(melBins)
    val im = DoubleArray(melBins)
    val power = DoubleArray(melBins)
    val melFrames = stftFrameCount(w.size, nFft, hop)
    val logmel = Array(melFrames) { DoubleArray(nMels) }
    var logmelMax = Double.NEGATIVE_INFINITY
    forEachFrame(w, nFft, hop) { t, frame ->
      applyWindow(frame, hannMel)
      fftMel.rfft(frame, re, im)
      for (b in 0 until melBins) power[b] = re[b] * re[b] + im[b] * im[b]
      val melOut = logmel[t]
      mel.apply(power, melOut)
      for (c in 0 until nMels) {
        val db = 10.0 * log10(maxOf(AMIN, melOut[c] + 1e-10))
        melOut[c] = db
        if (db > logmelMax) logmelMax = db
      }
    }
    val floor = logmelMax - TOP_DB
    val mfcc = Array(melFrames) { t ->
      val col = logmel[t]
      for (c in 0 until nMels) if (col[c] < floor) col[c] = floor
      VerifierDct.forward(col, nMfcc)
    }

    // ---- spectral centroid / rolloff (n_fft = 2048) ----
    val specBins = SPEC_NFFT / 2 + 1
    val sre = DoubleArray(specBins)
    val sim = DoubleArray(specBins)
    var centSum = 0.0
    var rollSum = 0.0
    var specFrames = 0
    forEachFrame(w, SPEC_NFFT, hop) { _, frame ->
      applyWindow(frame, hannSpec)
      fftSpec.rfft(frame, sre, sim)
      var total = 0.0
      var num = 0.0
      for (b in 0 until specBins) {
        val magB = sqrt(sre[b] * sre[b] + sim[b] * sim[b])
        sre[b] = magB // reuse sre as the magnitude row for the rolloff cumsum below
        total += magB
        num += specFreqs[b] * magB
      }
      centSum += if (total > 0.0) num / total else 0.0
      val threshold = ROLL_PERCENT * total
      var cum = 0.0
      var rollBin = 0
      for (b in 0 until specBins) {
        cum += sre[b]
        if (cum >= threshold) { rollBin = b; break }
      }
      rollSum += specFreqs[rollBin]
      specFrames++
    }

    // ---- zero-crossing rate (frame_length = 2048, edge pad) ----
    val zcr = zeroCrossingRateMean(w, SPEC_NFFT, hop)

    // ---- aggregate to 109 dims ----
    val out = DoubleArray(2 * nMels + 2 * nMfcc + 3)
    var p = 0
    // logmel mean/std over frames, per mel channel
    for (c in 0 until nMels) { val (m, s) = meanStdOverFrames(logmel, c); out[p] = m; out[p + nMels] = s; p++ }
    p = 2 * nMels
    for (c in 0 until nMfcc) { val (m, s) = meanStdOverFrames(mfcc, c); out[p] = m; out[p + nMfcc] = s; p++ }
    p = 2 * nMels + 2 * nMfcc
    out[p] = centSum / specFrames
    out[p + 1] = rollSum / specFrames
    out[p + 2] = zcr
    return out
  }

  private fun rmsNormalize(x: FloatArray): DoubleArray {
    var sum = 0.0
    for (v in x) sum += v.toDouble() * v.toDouble()
    val r = sqrt(sum / x.size) + 1e-9
    val g = TARGET_RMS / r
    return DoubleArray(x.size) { x[it].toDouble() * g }
  }

  /** Centered STFT framing with zero ('constant') padding of [nFftLen]/2 each side, matching librosa.stft. */
  private inline fun forEachFrame(w: DoubleArray, nFftLen: Int, hopLen: Int, body: (Int, DoubleArray) -> Unit) {
    val pad = nFftLen / 2
    val padded = DoubleArray(w.size + 2 * pad)
    for (i in w.indices) padded[pad + i] = w[i]
    val frames = stftFrameCount(w.size, nFftLen, hopLen)
    val frame = DoubleArray(nFftLen)
    for (t in 0 until frames) {
      System.arraycopy(padded, t * hopLen, frame, 0, nFftLen)
      body(t, frame)
    }
  }

  private fun applyWindow(frame: DoubleArray, window: DoubleArray) {
    for (i in frame.indices) frame[i] *= window[i]
  }

  private fun meanStdOverFrames(rows: Array<DoubleArray>, col: Int): Pair<Double, Double> {
    val nF = rows.size
    var sum = 0.0
    for (t in 0 until nF) sum += rows[t][col]
    val mean = sum / nF
    var v = 0.0
    for (t in 0 until nF) { val d = rows[t][col] - mean; v += d * d }
    return mean to sqrt(v / nF) // population std (ddof = 0), matching numpy
  }

  private fun zeroCrossingRateMean(w: DoubleArray, frameLen: Int, hopLen: Int): Double {
    val pad = frameLen / 2
    val padded = DoubleArray(w.size + 2 * pad)
    for (i in 0 until pad) padded[i] = w[0]
    for (i in w.indices) padded[pad + i] = w[i]
    for (i in 0 until pad) padded[pad + w.size + i] = w[w.size - 1]
    val frames = stftFrameCount(w.size, frameLen, hopLen)
    var rateSum = 0.0
    for (t in 0 until frames) {
      val off = t * hopLen
      var prevPos = clipped(padded[off]) >= 0.0
      var crossings = 0
      for (i in 1 until frameLen) {
        val pos = clipped(padded[off + i]) >= 0.0
        if (pos != prevPos) crossings++
        prevPos = pos
      }
      rateSum += crossings.toDouble() / frameLen
    }
    return rateSum / frames
  }

  private fun clipped(v: Double): Double = if (v <= ZC_THRESHOLD && v >= -ZC_THRESHOLD) 0.0 else v

  companion object {
    const val SR = 16000
    const val WIN = 24000 // 1.5 s
    const val N_FFT = 400
    const val HOP = 160
    const val N_MELS = 40
    const val N_MFCC = 13
    const val DIM = 109
    private const val SPEC_NFFT = 2048
    private const val TARGET_RMS = 0.1
    private const val AMIN = 1e-10
    private const val TOP_DB = 80.0
    private const val ROLL_PERCENT = 0.85
    private const val ZC_THRESHOLD = 1e-10
    private val LN10 = ln(10.0)

    fun stftFrameCount(n: Int, nFft: Int, hop: Int): Int {
      val padded = n + 2 * (nFft / 2)
      return 1 + (padded - nFft) / hop
    }

    private fun log10(x: Double): Double = ln(x) / LN10

    fun hann(n: Int): DoubleArray = DoubleArray(n) { 0.5 - 0.5 * cos(2.0 * Math.PI * it / n) }
  }
}
