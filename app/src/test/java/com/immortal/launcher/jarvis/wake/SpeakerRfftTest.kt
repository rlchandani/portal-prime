/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/** The float32 KISS FFT port ([SpeakerRfft]) against the double-precision [FloatFft]. */
class SpeakerRfftTest {
  @Test fun matchesADoublePrecisionDft() {
    val n = 512
    var state = 12345L
    val x = FloatArray(n) {
      state = (state * 1664525L + 1013904223L) and 0xFFFFFFFFL
      ((state ushr 16).toInt() - 32768).toFloat()
    }
    val re = FloatArray(n / 2 + 1); val im = FloatArray(n / 2 + 1)
    SpeakerRfft(n).forward(x, re, im)
    val dRe = DoubleArray(n / 2 + 1); val dIm = DoubleArray(n / 2 + 1)
    FloatFft(n).rfft(DoubleArray(n) { x[it].toDouble() }, dRe, dIm)
    var peak = 0.0
    for (k in dRe.indices) peak = maxOf(peak, hypot(dRe[k], dIm[k]))
    for (k in dRe.indices) {
      assertTrue("bin $k re", abs(re[k] - dRe[k]) <= 1e-6 * peak)
      assertTrue("bin $k im", abs(im[k] - dIm[k]) <= 1e-6 * peak)
    }
    assertEquals(0f, im[0]); assertEquals(0f, im[n / 2])
  }

  @Test fun rejectsUnsupportedLengths() {
    assertThrows(IllegalArgumentException::class.java) { SpeakerRfft(7) }
    assertThrows(IllegalArgumentException::class.java) { SpeakerRfft(400) } // 200 = 4*2*25: radix 5 unsupported
  }
}
