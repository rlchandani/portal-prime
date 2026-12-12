/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 *
 * Ported from KISS FFT (kiss_fft.c / kiss_fftr.c, commit febd4caeed32e33ad8b2e0bb5ea77542c40f18ec), Copyright (c)
 * 2003-2010 Mark Borgerding, BSD 3-Clause License (see assets/wake/speaker/NOTICE).
 */
package com.immortal.launcher.jarvis.wake

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A float32 port of KISS FFT's real forward transform (`kiss_fftr`), the FFT inside kaldi-native-fbank — the
 * front end the stage-3 speaker-check prototype used. Reproducing its float arithmetic (same radix-4/2
 * decomposition, same twiddles, same operation order) rather than using a double FFT keeps [SpeakerFbank] within
 * 5e-5 of the prototype (vs ~2e-4 with a double FFT): on quiet frames the reference's own float rounding dominates.
 *
 * The reference build (clang, arm64) contracts `a*b ± c*d` into one fused multiply-add on the left product; [fma]
 * reproduces that (Math.fma needs API 33, so the float product is formed exactly in double and rounded once).
 * Only power-of-two-friendly factors 4 and 2 are supported (the fbank uses n = 512). Not thread-safe (scratch).
 */
internal class SpeakerRfft(n: Int) {
  private val ncfft: Int
  private val factors: IntArray
  private val twR: FloatArray
  private val twI: FloatArray
  private val superR: FloatArray
  private val superI: FloatArray
  private val inR: FloatArray
  private val inI: FloatArray
  private val outR: FloatArray
  private val outI: FloatArray

  init {
    require(n >= 4 && n % 2 == 0) { "real FFT length must be even and >= 4: $n" }
    ncfft = n / 2
    factors = factor(ncfft)
    twR = FloatArray(ncfft) { cos(-2.0 * PI * it / ncfft).toFloat() }
    twI = FloatArray(ncfft) { sin(-2.0 * PI * it / ncfft).toFloat() }
    superR = FloatArray(ncfft / 2) { cos(-PI * ((it + 1).toDouble() / ncfft + 0.5)).toFloat() }
    superI = FloatArray(ncfft / 2) { sin(-PI * ((it + 1).toDouble() / ncfft + 0.5)).toFloat() }
    inR = FloatArray(ncfft); inI = FloatArray(ncfft)
    outR = FloatArray(ncfft); outI = FloatArray(ncfft)
  }

  /** Forward real FFT of [time] (length n): writes bins `0..n/2` into [re]/[im] (each length >= n/2 + 1). */
  fun forward(time: FloatArray, re: FloatArray, im: FloatArray) {
    require(time.size == 2 * ncfft) { "expected ${2 * ncfft} samples, got ${time.size}" }
    for (k in 0 until ncfft) { inR[k] = time[2 * k]; inI[k] = time[2 * k + 1] }
    work(0, 0, 1, 0)
    val dcR = outR[0]
    val dcI = outI[0]
    re[0] = dcR + dcI; im[0] = 0f
    re[ncfft] = dcR - dcI; im[ncfft] = 0f
    for (k in 1..ncfft / 2) {
      val pkR = outR[k]; val pkI = outI[k]
      val pnkR = outR[ncfft - k]; val pnkI = -outI[ncfft - k]
      val f1kR = pkR + pnkR; val f1kI = pkI + pnkI
      val f2kR = pkR - pnkR; val f2kI = pkI - pnkI
      val sR = superR[k - 1]; val sI = superI[k - 1]
      val twr = fma(f2kR, sR, -(f2kI * sI))
      val twi = fma(f2kR, sI, f2kI * sR)
      re[k] = (f1kR + twr) * HALF; im[k] = (f1kI + twi) * HALF
      re[ncfft - k] = (f1kR - twr) * HALF; im[ncfft - k] = (twi - f1kI) * HALF
    }
  }

  /** kf_work: out[o ..) = DFT of the input decimated by fstride from f, for the factor stage at [fi]. */
  private fun work(o: Int, f: Int, fstride: Int, fi: Int) {
    val p = factors[fi]
    val m = factors[fi + 1]
    if (m == 1) {
      for (j in 0 until p) { outR[o + j] = inR[f + j * fstride]; outI[o + j] = inI[f + j * fstride] }
    } else {
      for (j in 0 until p) work(o + j * m, f + j * fstride, fstride * p, fi + 2)
    }
    when (p) {
      4 -> bfly4(o, fstride, m)
      2 -> bfly2(o, fstride, m)
      else -> error("unsupported radix $p")
    }
  }

  private fun bfly2(o: Int, fstride: Int, m: Int) {
    for (k in 0 until m) {
      val a = o + k
      val b = a + m
      val wR = twR[k * fstride]; val wI = twI[k * fstride]
      val tR = fma(outR[b], wR, -(outI[b] * wI))
      val tI = fma(outR[b], wI, outI[b] * wR)
      outR[b] = outR[a] - tR; outI[b] = outI[a] - tI
      outR[a] += tR; outI[a] += tI
    }
  }

  private fun bfly4(o: Int, fstride: Int, m: Int) {
    for (k in 0 until m) {
      val i0 = o + k
      val i1 = i0 + m
      val i2 = i0 + 2 * m
      val i3 = i0 + 3 * m
      val w1 = k * fstride
      val w2 = 2 * k * fstride
      val w3 = 3 * k * fstride
      val s0R = fma(outR[i1], twR[w1], -(outI[i1] * twI[w1]))
      val s0I = fma(outR[i1], twI[w1], outI[i1] * twR[w1])
      val s1R = fma(outR[i2], twR[w2], -(outI[i2] * twI[w2]))
      val s1I = fma(outR[i2], twI[w2], outI[i2] * twR[w2])
      val s2R = fma(outR[i3], twR[w3], -(outI[i3] * twI[w3]))
      val s2I = fma(outR[i3], twI[w3], outI[i3] * twR[w3])
      val s5R = outR[i0] - s1R; val s5I = outI[i0] - s1I
      outR[i0] += s1R; outI[i0] += s1I
      val s3R = s0R + s2R; val s3I = s0I + s2I
      val s4R = s0R - s2R; val s4I = s0I - s2I
      outR[i2] = outR[i0] - s3R; outI[i2] = outI[i0] - s3I
      outR[i0] += s3R; outI[i0] += s3I
      outR[i1] = s5R + s4I; outI[i1] = s5I - s4R
      outR[i3] = s5R - s4I; outI[i3] = s5I + s4R
    }
  }

  companion object {
    private const val HALF = 0.5f

    /** One rounding of `a * b + c`, like the fused multiply-add of the reference build. */
    fun fma(a: Float, b: Float, c: Float): Float = (a.toDouble() * b.toDouble() + c.toDouble()).toFloat()

    /** kf_factor: powers of 4, then 2 (then odd primes, unsupported here), as `p1, m1, p2, m2, ...`. */
    private fun factor(size: Int): IntArray {
      val out = ArrayList<Int>()
      var n = size
      var p = 4
      val floorSqrt = kotlin.math.floor(kotlin.math.sqrt(n.toDouble()))
      do {
        while (n % p != 0) {
          p = when (p) { 4 -> 2; 2 -> 3; else -> p + 2 }
          if (p > floorSqrt) p = n
        }
        n /= p
        out += p; out += n
      } while (n > 1)
      require(out.chunked(2).all { it[0] == 2 || it[0] == 4 }) { "only radix-2/4 lengths are supported: $size" }
      return out.toIntArray()
    }
  }
}
