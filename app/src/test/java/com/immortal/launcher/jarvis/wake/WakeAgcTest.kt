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
import kotlin.math.abs

/**
 * The adaptive pre-gain. Far, soft speech is raised up to the ×16 ceiling. A shout brings the gain down by 1 dB per
 * 10 ms until it fits.
 * The gain holds through the pause between words and recovers at 3 dB/s.
 *
 * Measured on Family (2026-11-22, VOICE_RECOGNITION, 68 synthetic "Hey Jarvis" attempts at three loudness levels from
 * the Mac speaker), counting attempts that woke at the window-5 mean > 0.85. Fixed ×32: 31. Instant-attack AGC: 33.
 * This gradual AGC: 41.
 */
class WakeAgcTest {
  private val blockBytes = WakeAgc.BLOCK_SAMPLES * 2

  private fun block(peak: Int) = ByteArray(blockBytes).also { out ->
    for (i in 0 until WakeAgc.BLOCK_SAMPLES) {
      val s = if (i % 2 == 0) peak else -peak
      out[2 * i] = s.toByte(); out[2 * i + 1] = (s shr 8).toByte()
    }
  }

  private fun peakOf(pcm: ByteArray) =
      (0 until pcm.size / 2).maxOf { abs((pcm[2 * it + 1].toInt() shl 8) or (pcm[2 * it].toInt() and 0xFF)) }

  private fun WakeAgc.feed(peak: Int, blocks: Int): WakeAgc {
    var agc = this
    repeat(blocks) { agc = agc.apply(block(peak), 0, blockBytes) }
    return agc
  }

  @Test fun farSpeechGetsTheFullGain() {
    val pcm = block(20)
    val next = WakeAgc().apply(pcm, 0, pcm.size)
    assertEquals(WakeAgc.MAX_GAIN, next.gain, 0.001f)
    assertEquals(20 * WakeAgc.MAX_GAIN.toInt(), peakOf(pcm))
  }

  @Test fun aShoutLowersTheGainByOneDecibelPerBlock() {
    val next = WakeAgc().apply(block(7264), 0, blockBytes)
    assertEquals(WakeAgc.MAX_GAIN * WakeAgc.ATTACK_STEP, next.gain, 0.001f)
  }

  @Test fun aSustainedShoutSettlesUnclipped() {
    val agc = WakeAgc().feed(7264, 40)
    val pcm = block(7264)
    agc.apply(pcm, 0, pcm.size)
    assertTrue("peak ${peakOf(pcm)}", peakOf(pcm) <= WakeAgc.TARGET_PEAK)
  }

  @Test fun fullScaleInputSettlesAtUnityGain() {
    assertEquals(WakeAgc.MIN_GAIN, WakeAgc().feed(32767, 60).gain, 0.001f)
  }

  @Test fun gainHoldsThroughAPauseBetweenWords() {
    val loud = WakeAgc().feed(7264, 5) // still lowering: each block restarts the hold
    val paused = loud.feed(10, WakeAgc.HOLD_BLOCKS)
    assertEquals(loud.gain, paused.gain, 0.001f)
  }

  @Test fun gainRecoversSlowlyAfterTheHold() {
    val held = WakeAgc().feed(7264, 5).feed(10, WakeAgc.HOLD_BLOCKS)
    val oneStep = held.feed(10, 1)
    assertEquals(held.gain * WakeAgc.RELEASE_STEP, oneStep.gain, 0.001f)
    assertEquals(WakeAgc.MAX_GAIN, oneStep.feed(10, 2_000).gain, 0.001f)
  }

  @Test fun onlyTheGivenRangeIsTouched() {
    val pcm = block(20) + block(20)
    WakeAgc().apply(pcm, 0, blockBytes)
    assertEquals(20, abs((pcm[pcm.size - 1].toInt() shl 8) or (pcm[pcm.size - 2].toInt() and 0xFF)))
  }

  @Test fun theCeilingIsCappedWellBelowThirtyTwo() {
    // The false-fire defence: the pre-gain must never reach the old ×32 that amplified quiet ambient into the model.
    assertTrue("MAX_GAIN ${WakeAgc.MAX_GAIN}", WakeAgc.MAX_GAIN <= 16f)
  }

  @Test fun gainNeverExceedsTheCeilingEvenOnEndlessSilence() {
    // Far/soft and silent input both pull toward the ceiling; it must clamp there, never past it.
    val held = WakeAgc().feed(0, 5_000)
    assertEquals(WakeAgc.MAX_GAIN, held.gain, 0.001f)
    assertTrue(held.gain <= WakeAgc.MAX_GAIN)
  }

  @Test fun silenceKeepsFullGain() {
    val pcm = ByteArray(blockBytes)
    assertEquals(WakeAgc.MAX_GAIN, WakeAgc().apply(pcm, 0, pcm.size).gain, 0.001f)
  }

  @Test fun applyingNeverChangesThePreviousState() {
    val before = WakeAgc()
    before.apply(block(7264), 0, blockBytes)
    assertEquals(WakeAgc(), before)
  }
}
