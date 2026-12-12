/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max

/** Row-major `[frames][SpeakerFbank.NUM_BINS]` log-mel features, ready to be the `feats` tensor `[1, frames, 80]`. */
internal class SpeakerFeatures(val frames: Int, val data: FloatArray)

/**
 * The stage-3 speaker check's front end: the training-matched Kaldi fbank of the WeSpeaker ResNet34 speaker model,
 * a port of the offline prototype (wake-research stage3/scripts/common.py `fbank`, which runs kaldi-native-fbank
 * 1.23.3 with exactly the options WeSpeaker's training code passes to torchaudio's `compliance.kaldi.fbank`;
 * verified there to embedding cosine 1.000000 against torchaudio). It follows kaldi-native-fbank's float32
 * arithmetic step by step (float frame processing, the KISS FFT in [SpeakerRfft], float mel weights and sums), so
 * it matches the prototype to <5e-5 on the golden fixtures (a double-precision version only reached ~2e-4):
 *
 *  - waveform in [-1, 1] scaled by 32768 (WeSpeaker trains on int16-range samples), dither 0;
 *  - 25 ms / 10 ms frames, `snip_edges` (only whole frames: `1 + (n - 400) / 160`);
 *  - per frame: remove the DC offset, pre-emphasis 0.97 (Kaldi form, `x[0] -= 0.97 * x[0]`), symmetric Hamming
 *    window `0.54 - 0.46 cos(2 pi i / 399)`, zero-pad to 512, power spectrum;
 *  - 80 triangular Kaldi mel filters (mel = 1127 ln(1 + f / 700)) from 20 Hz to Nyquist over FFT bins 0..255,
 *    no energy coefficient, natural log floored at FLT_EPSILON;
 *  - CMN: the per-utterance mean of every bin is subtracted.
 *
 * sherpa-onnx's own extractor is NOT used: its defaults differ (povey window, 7.6 kHz top, no snip_edges) and cost
 * accuracy in the prototype. Golden parity against kaldi-native-fbank: SpeakerFbankTest. Pure (no Android). Not
 * thread-safe: one instance per thread (it reuses FFT scratch).
 */
internal class SpeakerFbank {
  private val fft = SpeakerRfft(PADDED)
  private val frame = FloatArray(PADDED)
  private val re = FloatArray(PADDED / 2 + 1)
  private val im = FloatArray(PADDED / 2 + 1)
  private val power = FloatArray(FFT_BINS)

  /** CMN-normalised features of [window] (16 kHz samples in [-1, 1], at least [FRAME_LENGTH] long). */
  fun compute(window: FloatArray): SpeakerFeatures {
    val raw = computeRaw(window)
    val out = raw.data.copyOf()
    // numpy's float32 `feats.mean(0)`: a sequential float sum down each column, then one float division.
    for (b in 0 until NUM_BINS) {
      var sum = 0f
      for (t in 0 until raw.frames) sum += out[t * NUM_BINS + b]
      val mean = sum / raw.frames
      for (t in 0 until raw.frames) out[t * NUM_BINS + b] -= mean
    }
    return SpeakerFeatures(raw.frames, out)
  }

  /** The log-mel features BEFORE CMN (exposed for the parity test; the model always takes [compute]). */
  fun computeRaw(window: FloatArray): SpeakerFeatures {
    val frames = frameCount(window.size)
    require(frames > 0) { "speaker window too short for fbank: ${window.size} samples (need $FRAME_LENGTH)" }
    val out = FloatArray(frames * NUM_BINS)
    for (t in 0 until frames) processFrame(window, t * FRAME_SHIFT, out, t * NUM_BINS)
    return SpeakerFeatures(frames, out)
  }

  /** Kaldi ExtractWindow + ProcessWindow + FbankComputer::Compute for one frame, in float like the reference. */
  private fun processFrame(window: FloatArray, start: Int, out: FloatArray, outOffset: Int) {
    var sum = 0f
    for (i in 0 until FRAME_LENGTH) {
      frame[i] = window[start + i] * SCALE
      sum += frame[i]
    }
    val mean = sum / FRAME_LENGTH
    for (i in 0 until FRAME_LENGTH) frame[i] -= mean
    for (i in FRAME_LENGTH - 1 downTo 1) frame[i] = SpeakerRfft.fma(frame[i - 1], -PREEMPH, frame[i])
    frame[0] = SpeakerRfft.fma(frame[0], -PREEMPH, frame[0])
    for (i in 0 until FRAME_LENGTH) frame[i] *= HAMMING[i]
    java.util.Arrays.fill(frame, FRAME_LENGTH, PADDED, 0f)
    fft.forward(frame, re, im)
    power[0] = re[0] * re[0]
    for (k in 1 until FFT_BINS) power[k] = SpeakerRfft.fma(re[k], re[k], im[k] * im[k])
    for (m in 0 until NUM_BINS) {
      val w = MEL_WEIGHTS[m]
      val first = MEL_FIRST[m]
      var energy = 0f
      for (k in w.indices) energy += w[k] * power[first + k]
      out[outOffset + m] = ln(max(energy, LOG_FLOOR).toDouble()).toFloat()
    }
  }

  companion object {
    const val SAMPLE_RATE = 16000
    const val NUM_BINS = 80
    const val FRAME_LENGTH = 400 // 25 ms
    const val FRAME_SHIFT = 160 // 10 ms
    private const val PADDED = 512 // round_to_power_of_two
    private const val FFT_BINS = PADDED / 2 // Kaldi's mel banks span bins 0..255 (Nyquist excluded)
    private const val SCALE = 32768f
    private const val PREEMPH = 0.97f
    private const val LOW_FREQ = 20f
    private const val HIGH_FREQ = SAMPLE_RATE / 2f
    /** std::numeric_limits<float>::epsilon(), Kaldi's log floor. */
    private const val LOG_FLOOR = 1.1920929e-7f

    /** Whole frames Kaldi's `snip_edges = true` yields for [samples] samples. */
    fun frameCount(samples: Int): Int = if (samples < FRAME_LENGTH) 0 else 1 + (samples - FRAME_LENGTH) / FRAME_SHIFT

    /** Kaldi's symmetric Hamming window, computed in double and stored as float. */
    private val HAMMING = FloatArray(FRAME_LENGTH) { (0.54 - 0.46 * cos(2.0 * PI / (FRAME_LENGTH - 1) * it)).toFloat() }

    /** Kaldi MelScale, in float like the reference. */
    private fun mel(hz: Float): Float = 1127f * ln((1f + hz / 700f).toDouble()).toFloat()

    // Kaldi MelBanks: NUM_BINS + 2 equally spaced mel edges; weight = triangle on the mel axis, strict edges.
    private val MEL_FIRST = IntArray(NUM_BINS)
    private val MEL_WEIGHTS: Array<FloatArray>

    init {
      val melLow = mel(LOW_FREQ)
      val melDelta = (mel(HIGH_FREQ) - melLow) / (NUM_BINS + 1)
      val binWidth = SAMPLE_RATE.toFloat() / PADDED
      MEL_WEIGHTS = Array(NUM_BINS) { m ->
        val left = SpeakerRfft.fma(m.toFloat(), melDelta, melLow)
        val center = SpeakerRfft.fma((m + 1).toFloat(), melDelta, melLow)
        val right = SpeakerRfft.fma((m + 2).toFloat(), melDelta, melLow)
        val full = FloatArray(FFT_BINS) { k ->
          val f = mel(binWidth * k)
          when {
            f <= left || f >= right -> 0f
            f <= center -> (f - left) / (center - left)
            else -> (right - f) / (right - center)
          }
        }
        val first = full.indexOfFirst { it > 0f }
        val last = full.indexOfLast { it > 0f }
        check(first >= 0) { "empty mel bin $m" }
        MEL_FIRST[m] = first
        full.copyOfRange(first, last + 1)
      }
    }
  }
}
