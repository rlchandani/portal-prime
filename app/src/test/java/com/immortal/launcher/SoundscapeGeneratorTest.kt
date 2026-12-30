/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cheaper generator must make exactly the sound the old one made. Numbers only: nothing is played. */
class SoundscapeGeneratorTest {
  @Test fun everySoundIsBitIdenticalToTheOldGenerator() {
    for (kind in SOUNDS) for (seed in SEEDS) {
      val old = SoundscapeGeneratorBefore(kind, RATE, Random(seed))
      val new = SoundscapeGenerator(kind, RATE, Random(seed))
      val a = FloatArray(2)
      val b = FloatArray(2)
      var heard = false
      for (i in 0 until RATE * SECONDS) {
        old.next(a)
        new.next(b)
        if (a[0].toRawBits() != b[0].toRawBits() || a[1].toRawBits() != b[1].toRawBits()) {
          throw AssertionError("$kind, seed $seed, sample $i: was ${a[0]}/${a[1]}, now ${b[0]}/${b[1]}")
        }
        if (a[0] != 0f) heard = true
      }
      assertTrue("$kind must not be silence", heard)
    }
  }

  @Test fun theRandomSourcePassedInDecidesTheSamples() {
    for (kind in SOUNDS) {
      assertEquals(kind, firstSecond(kind, 1), firstSecond(kind, 1))
      assertFalse(kind, firstSecond(kind, 1) == firstSecond(kind, 2))
    }
  }

  @Test fun anUnknownSoundIsSilent() {
    val out = floatArrayOf(1f, 1f)
    SoundscapeGenerator("no-such-sound", RATE, Random(1)).next(out)
    assertEquals(listOf(0f, 0f), out.toList())
  }

  private fun firstSecond(kind: String, seed: Int): List<Float> {
    val generator = SoundscapeGenerator(kind, RATE, Random(seed))
    val out = FloatArray(2)
    return List(RATE) { generator.next(out); out[0] }
  }

  private companion object {
    const val RATE = 44100
    /** Longer than the slower ocean wave (19 s), so both waves start over at least once. */
    const val SECONDS = 20
    val SEEDS = listOf(1, 20261230)
    val SOUNDS = listOf(ScreensaverConfig.SOUND_WHITE, ScreensaverConfig.SOUND_PINK, ScreensaverConfig.SOUND_BROWN,
        ScreensaverConfig.SOUND_RAIN, ScreensaverConfig.SOUND_OCEAN, ScreensaverConfig.SOUND_FIREPLACE)
  }
}
