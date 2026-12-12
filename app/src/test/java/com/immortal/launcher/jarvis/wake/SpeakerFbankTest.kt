/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Parity of the on-device speaker-check front end ([SpeakerFbank]) with the stage-3 prototype's training-matched Kaldi
 * fbank (kaldi-native-fbank, see tools/wake/speaker_fixtures.py). `wake/speaker-fbank-fixtures.json` holds the
 * post-CMN 80-bin features (and, for some cases, the pre-CMN values) for deterministic synthetic signals from the
 * integer generator below, which is bit-identical to the Python one. No recorded audio is involved.
 */
class SpeakerFbankTest {
  private val doc = JSONObject(javaClass.classLoader!!.getResource("wake/speaker-fbank-fixtures.json")!!.readText())

  @Test fun matchesPrototypeKaldiFbankGoldenFeatures() {
    val fixtures = doc.getJSONArray("fixtures")
    assertTrue("expected fixtures", fixtures.length() >= 5)
    val fbank = SpeakerFbank()
    var overall = 0.0
    for (i in 0 until fixtures.length()) {
      val fx = fixtures.getJSONObject(i)
      val window = window(fx)
      val frames = fx.getInt("frames")
      val actual = fbank.compute(window)
      assertEquals("${fx.getString("name")} frames", frames, actual.frames)
      assertEquals(SpeakerFbank.frameCount(window.size), actual.frames)
      val err = maxAbsDiff(fx.getJSONArray("feats").let { a -> DoubleArray(a.length()) { a.getDouble(it) } }, actual.data)
      assertTrue("${fx.getString("name")} post-CMN maxErr=$err", err <= TOLERANCE)
      println("${fx.getString("name")}: post-CMN maxErr=$err")
      overall = maxOf(overall, err)
      if (fx.has("raw")) {
        val raw = fbank.computeRaw(window)
        val rawErr = maxAbsDiff(fx.getJSONArray("raw").let { a -> DoubleArray(a.length()) { a.getDouble(it) } }, raw.data)
        assertTrue("${fx.getString("name")} pre-CMN maxErr=$rawErr", rawErr <= TOLERANCE)
        println("${fx.getString("name")}: pre-CMN maxErr=$rawErr")
        overall = maxOf(overall, rawErr)
      }
    }
    println("speaker fbank parity OK: maxErr=$overall over ${fixtures.length()} fixtures")
  }

  @Test fun frameCountFollowsKaldiSnipEdges() {
    assertEquals(0, SpeakerFbank.frameCount(399))
    assertEquals(1, SpeakerFbank.frameCount(400))
    assertEquals(1, SpeakerFbank.frameCount(559))
    assertEquals(2, SpeakerFbank.frameCount(560))
    assertEquals(148, SpeakerFbank.frameCount(24000))
  }

  @Test fun rejectsWindowsShorterThanOneFrame() {
    assertThrows(IllegalArgumentException::class.java) { SpeakerFbank().compute(FloatArray(399)) }
  }

  @Test fun cmnLeavesEveryBinWithZeroMean() {
    val f = SpeakerFbank().compute(FloatArray(24000) { signal(24000, 7L)[it] / 32768f })
    for (b in 0 until SpeakerFbank.NUM_BINS) {
      var acc = 0.0
      for (t in 0 until f.frames) acc += f.data[t * SpeakerFbank.NUM_BINS + b]
      assertEquals(0.0, acc / f.frames, 1e-4)
    }
  }

  @Test fun inputIsNotMutated() {
    val window = FloatArray(4000) { signal(4000, 11L)[it] / 32768f }
    val copy = window.copyOf()
    SpeakerFbank().compute(window)
    assertTrue(window.contentEquals(copy))
  }

  private fun window(fx: JSONObject): FloatArray {
    val offset = fx.getInt("offset")
    val length = fx.getInt("length")
    val pcm = signal(offset + length, fx.getLong("seed"))
    return FloatArray(length) { pcm[offset + it] / 32768.0f }
  }

  private fun maxAbsDiff(expected: DoubleArray, actual: FloatArray): Double {
    assertEquals(expected.size, actual.size)
    var maxErr = 0.0
    for (k in expected.indices) maxErr = maxOf(maxErr, abs(expected[k] - actual[k]))
    return maxErr
  }

  private companion object {
    const val TOLERANCE = 1e-4

    /** Integer-only generator, bit-identical to tools/wake/speaker_fixtures.py (and VerifierFeaturesTest.signal). */
    fun signal(count: Int, seed: Long): IntArray {
      var state = seed and 0xFFFFFFFFL
      return IntArray(count) { n ->
        state = (state * 1664525L + 1013904223L) and 0xFFFFFFFFL
        val noise = (state ushr 16).toInt() - 32768
        val period = 18 + (n / 800) % 70
        val phase = n % period
        val tri = if (phase < period / 2) Math.floorDiv(4 * 8000 * phase, period) - 16000
        else 16000 - Math.floorDiv(4 * 8000 * (phase - period / 2), period)
        val s = when ((n / 4000) % 6) {
          0 -> 0
          1 -> noise shr 6
          2 -> tri + (noise shr 4)
          3 -> 3 * tri + (noise shr 2)
          4 -> (tri shr 3) + (noise shr 9)
          else -> noise
        }
        s.coerceIn(-32768, 32767)
      }
    }
  }
}
