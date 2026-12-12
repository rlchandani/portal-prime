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
import java.io.File

/**
 * The take rules of on-device enrollment ([SpeakerEnroll]), with a scripted stage 1 so no model is needed: trimming to
 * the 1.5 s ending at the peak (as the live engine and speaker_ondevice.peak_window do), refusing silent or unheard takes,
 * and the padded row order of spk.py.
 */
class SpeakerEnrollTest {
  private val step = LiveKitScorer.FRAME_SAMPLES

  /** A take of [steps] 80 ms steps whose sample values encode their index, at [level] amplitude. */
  private fun take(steps: Int, level: Float = 0.1f) = FloatArray(steps * step) { (if (it % 2 == 0) level else -level) * (1 + it % 7) / 7f }

  /** Stage 1 that returns [scores] in order, one per step. */
  private fun scripted(vararg scores: Float): (FloatArray) -> Float {
    var i = 0
    return { frame -> assertEquals(step, frame.size); scores[i++] }
  }

  @Test fun theWindowIsTheOneAndAHalfSecondsEndingAtTheFirstPeakStep() {
    val x = take(50)
    val scores = FloatArray(50) { 0.01f }.also { it[30] = 0.8f; it[31] = 0.7f; it[40] = 0.8f }
    val t = SpeakerEnroll.judge(x, scripted(*scores)) as SpeakerEnroll.Take.Accepted
    val end = 31 * step
    assertEquals(0.8f, t.peak)
    assertEquals(SpeakerVerifier.WINDOW_SAMPLES, t.window.size)
    assertTrue(t.window.contentEquals(x.copyOfRange(end - SpeakerVerifier.WINDOW_SAMPLES, end)))
  }

  @Test fun anEarlyPeakGivesAShorterWindowNotPadding() {
    val x = take(20)
    val scores = FloatArray(20) { 0f }.also { it[5] = 0.9f }
    val t = SpeakerEnroll.judge(x, scripted(*scores)) as SpeakerEnroll.Take.Accepted
    assertTrue(t.window.contentEquals(x.copyOfRange(0, 6 * step)))
  }

  @Test fun stageOneBelowThePromptFloorAsksAgain() {
    val scores = FloatArray(30) { 0.29f }
    assertEquals(SpeakerEnroll.Take.NotHeard(0.29f), SpeakerEnroll.judge(take(30), scripted(*scores)))
    val ok = FloatArray(30) { 0.30f }
    assertTrue(SpeakerEnroll.judge(take(30), scripted(*ok)) is SpeakerEnroll.Take.Accepted)
  }

  @Test fun aSilentTakeIsRefusedEvenIfStageOneFires() {
    val scores = FloatArray(30) { 0.9f }
    assertEquals(SpeakerEnroll.Take.Silent, SpeakerEnroll.judge(take(30, level = 0.0005f), scripted(*scores)))
  }

  @Test fun lessThanOneStepIsTooShort() {
    assertEquals(SpeakerEnroll.Take.TooShort, SpeakerEnroll.judge(FloatArray(step - 1), scripted()))
  }

  @Test fun rowsArePaddedAndOrderedLikeThePrototype() {
    val noise = SpeakerAssets.decodeNoise(listOf(File("src/main/assets/${SpeakerEnrollment.NOISE_ASSET}"),
        File("app/src/main/assets/${SpeakerEnrollment.NOISE_ASSET}")).first { it.isFile }.readBytes())
    val windows = List(SpeakerEnroll.TAKES) { k -> take(19, level = 0.05f * (k + 1)).copyOf(SpeakerVerifier.WINDOW_SAMPLES) }
    val seen = ArrayList<FloatArray>()
    val rows = SpeakerEnroll.rows(windows, noise) { w -> seen.add(w); floatArrayOf(seen.size.toFloat()) }
    assertEquals(SpeakerEnroll.TAKES * SpeakerAugment.COPIES, rows.size)
    // First the five clean windows, then each take's snr10 + far10 (spk.py en_idx order).
    for (k in 0 until SpeakerEnroll.TAKES) assertTrue(seen[k].contentEquals(windows[k]))
    for (k in 0 until SpeakerEnroll.TAKES) {
      val copies = SpeakerAugment.augment(windows[k], k, noise)
      assertTrue(seen[SpeakerEnroll.TAKES + 2 * k].contentEquals(copies[1]))
      assertTrue(seen[SpeakerEnroll.TAKES + 2 * k + 1].contentEquals(copies[2]))
    }
  }

  @Test(expected = IllegalArgumentException::class) fun exactlyFiveTakesAreNeeded() {
    SpeakerEnroll.rows(List(4) { FloatArray(100) }, emptyList()) { it }
  }

  @Test fun pcmBytesDecodeAsSignedLittleEndian() {
    val s = SpeakerEnroll.samples(byteArrayOf(0x00, 0x80.toByte(), 0xFF.toByte(), 0x7F, 0x01, 0x00))
    assertEquals(-1f, s[0])
    assertEquals(32767f / 32768f, s[1])
    assertEquals(1f / 32768f, s[2])
  }
}
