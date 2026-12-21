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

/**
 * "Hey Jarvis, <command>" in one breath through the openWakeWord engine's timing: stage 1 crosses as "Jarvis" ends,
 * the score is followed for [peakFrames] frames, the speaker check runs (no reads, AudioRecord keeps buffering), then
 * the fire triggers the handoff and the bridge reads on. The handed-off speech must contain the whole command —
 * the first word was lost when the command started at the fire (owner, 2026-12-20).
 */
class NogapAnchorTest {
  private val frame = NogapPlan.OWW_FRAME_BYTES
  private val wakeLevel: Short = 8_000
  private val commandLevel: Short = 12_000

  /** Square wave of [level] at [hz] for [ms] — voiced enough for [NogapVad] (ZCR 2·hz/16000). */
  private fun tone(level: Short, hz: Int, ms: Int): ShortArray {
    val n = NogapPlan.SAMPLE_RATE * ms / 1000
    val half = NogapPlan.SAMPLE_RATE / hz / 2
    return ShortArray(n) { if ((it / half) % 2 == 0) level else (-level).toShort() }
  }

  private fun silence(ms: Int) = ShortArray(NogapPlan.SAMPLE_RATE * ms / 1000)

  private fun bytes(s: ShortArray) = ByteArray(s.size * 2).also { b ->
    s.forEachIndexed { i, v -> b[2 * i] = (v.toInt() and 0xff).toByte(); b[2 * i + 1] = (v.toInt() shr 8).toByte() }
  }

  private fun commandSamples(pcm: ByteArray): Int = (0 until pcm.size / 2).count {
    val v = ((pcm[2 * it + 1].toInt() shl 8) or (pcm[2 * it].toInt() and 0xff)).toShort()
    v == commandLevel || v == (-commandLevel).toShort()
  }

  /** Runs the engine timing; [anchored] = today's command start at the crossing, false = the old start at the fire. */
  private fun handoff(peakFrames: Int, anchored: Boolean): Pair<ByteArray, Int> {
    // 960 ms before + "Hey Jarvis" (640 ms) ending exactly at a frame boundary, then the command right away.
    val audio = bytes(silence(960) + tone(wakeLevel, 300, 640) + tone(commandLevel, 500, 900) + silence(800))
    val crossingFrame = (960 + 640) / 80 - 1 // stage 1 crosses on the frame where "Jarvis" ends
    val fireFrame = crossingFrame + peakFrames + 1 // the frame that stops rising ends the peak follow
    val buf = NogapBuffer()
    for (f in 0..fireFrame) buf.feedPreroll(audio.copyOfRange(f * frame, (f + 1) * frame), frame)
    buf.trigger(commandBackBytes = if (anchored) NogapPlan.commandBackBytes(peakFrames) else 0)
    var f = fireFrame + 1
    while ((f + 1) * frame <= audio.size) { buf.feedCommand(audio.copyOfRange(f * frame, (f + 1) * frame), frame); f++ }
    return buf.speechPrefix() to commandSamples(audio)
  }

  @Test fun theWholeCommandIsHandedOffForEveryPeakFollowLength() {
    for (peakFrames in 0..5) {
      val (prefix, total) = handoff(peakFrames, anchored = true)
      assertEquals("peakFrames=$peakFrames", total, commandSamples(prefix))
    }
  }

  @Test fun theOldStartAtTheFireLostTheFirstWord() {
    val (prefix, total) = handoff(peakFrames = 3, anchored = false)
    val lostMs = (total - commandSamples(prefix)) * 1000 / NogapPlan.SAMPLE_RATE
    assertTrue("old behaviour lost ${lostMs} ms of the command", lostMs >= 150)
  }
}
