/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import java.util.Locale
import kotlin.math.tanh
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Times the old and the new sample code in turn and prints the medians. No player, no AudioTrack, no sound.
 *
 * "generator" is the noise alone; "all" adds the volume, tanh and 16-bit steps the player also does for every sample,
 * so "all" is the saving a Portal could see. Timings never fail the test (a busy build machine would); what is
 * asserted is that both gave the same 16-bit samples. The lines start with SOUNDSCAPE and are in the test's XML report.
 *
 * Runs only with SOUNDSCAPE_SECONDS in the environment (60 is the full measurement); otherwise it is skipped.
 */
class SoundscapeCostTest {
  @Test fun printsWhatEachSoundCostsBeforeAndNow() {
    val asked = System.getenv("SOUNDSCAPE_SECONDS")
    assumeTrue("Set SOUNDSCAPE_SECONDS to measure", !asked.isNullOrBlank())
    val seconds = asked.orEmpty().trim().toInt().coerceIn(1, 600)
    val frames = RATE * seconds
    println("SOUNDSCAPE $seconds s of sound, $ROUNDS rounds, median ms; java ${System.getProperty("java.version")}")
    val savings = SOUNDS.map { kind ->
      val generator = compare(frames, { oldGenerator(kind, it) }, { newGenerator(kind, it) }, kind)
      val all = compare(frames, { oldAll(kind, it) }, { newAll(kind, it) }, kind)
      println("SOUNDSCAPE %-9s generator %8.2f -> %8.2f (%5.1f%% less)   all %8.2f -> %8.2f (%5.1f%% less)".format(
          Locale.ROOT, kind, generator.oldMs, generator.newMs, generator.saved, all.oldMs, all.newMs, all.saved))
      all.saved
    }
    println("SOUNDSCAPE best saving, all: %.1f%%; the slice needs at least 20%% for one sound".format(
        Locale.ROOT, savings.maxOrNull()))
  }

  private class Cost(val oldMs: Double, val newMs: Double) {
    val saved: Double get() = (1 - newMs / oldMs) * 100
  }

  /** Old-new, then new-old, and so on: a machine that gets warmer or busier doesn't favour one of them. */
  private fun compare(frames: Int, old: (Int) -> Long, new: (Int) -> Long, kind: String): Cost {
    val oldTimes = ArrayList<Double>()
    val newTimes = ArrayList<Double>()
    for (round in -WARM_UP until ROUNDS) {
      var oldSum = 0L
      var newSum = 0L
      fun timeOld(): Double = millis { oldSum = old(frames) }
      fun timeNew(): Double = millis { newSum = new(frames) }
      val oldFirst = round % 2 == 0
      val first = if (oldFirst) timeOld() else timeNew()
      val second = if (oldFirst) timeNew() else timeOld()
      assertEquals("$kind: same samples", oldSum, newSum)
      if (round >= 0) {
        oldTimes += if (oldFirst) first else second
        newTimes += if (oldFirst) second else first
      }
    }
    return Cost(median(oldTimes), median(newTimes))
  }

  private inline fun millis(work: () -> Unit): Double {
    val began = System.nanoTime()
    work()
    return (System.nanoTime() - began) / 1e6
  }

  private fun median(times: List<Double>): Double {
    val sorted = times.sorted()
    return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
  }

  // Four separate loops (the helpers are inlined), so the JVM compiles old and new on equal terms.
  private fun oldGenerator(kind: String, frames: Int): Long {
    val g = SoundscapeGeneratorBefore(kind, RATE, Random(SEED))
    return sumRaw(frames) { g.next(it) }
  }

  private fun newGenerator(kind: String, frames: Int): Long {
    val g = SoundscapeGenerator(kind, RATE, Random(SEED))
    return sumRaw(frames) { g.next(it) }
  }

  private fun oldAll(kind: String, frames: Int): Long {
    val g = SoundscapeGeneratorBefore(kind, RATE, Random(SEED))
    return sumPcm(frames) { g.next(it) }
  }

  private fun newAll(kind: String, frames: Int): Long {
    val g = SoundscapeGenerator(kind, RATE, Random(SEED))
    return sumPcm(frames) { g.next(it) }
  }

  /** The sum keeps the JVM from skipping the work, and shows that both made the same samples. */
  private inline fun sumRaw(frames: Int, next: (FloatArray) -> Unit): Long {
    val lr = FloatArray(2)
    var sum = 0L
    for (i in 0 until frames) {
      next(lr)
      sum = sum * 31 + lr[0].toRawBits()
      sum = sum * 31 + lr[1].toRawBits()
    }
    return sum
  }

  /** As SoundscapePlayer.render after its fade-in. */
  private inline fun sumPcm(frames: Int, next: (FloatArray) -> Unit): Long {
    val lr = FloatArray(2)
    var sum = 0L
    for (i in 0 until frames) {
      next(lr)
      sum = sum * 31 + pcm(tanh(lr[0] * GAIN))
      sum = sum * 31 + pcm(tanh(lr[1] * GAIN))
    }
    return sum
  }

  private fun pcm(s: Float): Short = (s.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

  private companion object {
    const val RATE = 44100
    const val ROUNDS = 10
    const val WARM_UP = 2
    const val SEED = 20261230
    const val GAIN = 0.5f
    val SOUNDS = listOf(ScreensaverConfig.SOUND_WHITE, ScreensaverConfig.SOUND_PINK, ScreensaverConfig.SOUND_BROWN,
        ScreensaverConfig.SOUND_RAIN, ScreensaverConfig.SOUND_OCEAN, ScreensaverConfig.SOUND_FIREPLACE)
  }
}
