/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** The float FFT against a naive DFT, for both the power-of-two (2048) and Bluestein (400) paths the verifier uses. */
class FloatFftTest {
  @Test fun matchesNaiveDftForPowerOfTwo() = check(2048)

  @Test fun matchesNaiveDftForNonPowerOfTwo() = check(400) // 400 = 2^4 * 5^2 -> Bluestein

  private fun check(n: Int) {
    val x = DoubleArray(n) { sin(0.013 * it) + 0.5 * cos(0.07 * it + 1.0) + if (it % 17 == 0) 1.3 else 0.0 }
    val bins = n / 2 + 1
    val re = DoubleArray(bins)
    val im = DoubleArray(bins)
    FloatFft(n).rfft(x, re, im)
    var maxErr = 0.0
    for (k in 0 until bins) {
      var dr = 0.0
      var di = 0.0
      for (t in 0 until n) {
        val ang = -2.0 * Math.PI * k * t / n
        dr += x[t] * cos(ang)
        di += x[t] * sin(ang)
      }
      maxErr = maxOf(maxErr, kotlin.math.abs(re[k] - dr), kotlin.math.abs(im[k] - di))
    }
    assertTrue("n=$n max FFT-vs-DFT error $maxErr", maxErr < 1e-6)
  }

  @Test fun dcBinIsTheSum() {
    val n = 400
    val x = DoubleArray(n) { 1.0 }
    val re = DoubleArray(n / 2 + 1)
    val im = DoubleArray(n / 2 + 1)
    FloatFft(n).rfft(x, re, im)
    assertEquals(400.0, re[0], 1e-6)
    assertEquals(0.0, im[0], 1e-6)
  }
}
