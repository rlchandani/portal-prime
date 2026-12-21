/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pre-roll window, trigger snapshot ordering, command accumulation and the hard cap of the handoff buffer. */
class NogapBufferTest {
  private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
  private fun ramp(from: Int, count: Int) = ByteArray(count) { (from + it).toByte() }

  @Test fun nothingBeforeTheTrigger() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.feedPreroll(bytes(1, 2, 3, 4), 4)
    assertArrayEquals(ByteArray(0), buf.pcm())
    assertFalse(buf.full())
  }

  @Test fun triggerStartsTheUtteranceWithThePreRoll() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.feedPreroll(bytes(1, 2, 3, 4), 4)
    buf.trigger()
    assertArrayEquals(bytes(1, 2, 3, 4), buf.pcm())
  }

  @Test fun theCommandCanStartBackInsideThePreRoll() {
    // A late fire (stage-1 peak follow + speaker check): the command began [commandBackBytes] before the trigger.
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.feedPreroll(bytes(1, 2, 3, 4, 5, 6, 7, 8), 8)
    buf.trigger(commandBackBytes = 4)
    assertEquals(4, buf.commandStart())
    assertArrayEquals(bytes(1, 2, 3, 4, 5, 6, 7, 8), buf.pcm())
  }

  @Test fun aCommandStartFurtherBackThanThePreRollClampsToItsStart() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.feedPreroll(bytes(1, 2, 3, 4), 4)
    buf.trigger(commandBackBytes = 100)
    assertEquals(0, buf.commandStart())
  }

  @Test fun anOddBackOffsetStaysSampleAligned() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.feedPreroll(bytes(1, 2, 3, 4, 5, 6, 7, 8), 8)
    buf.trigger(commandBackBytes = 3)
    assertEquals(4, buf.commandStart()) // 8 - 3 = 5 → down to the sample boundary at 4
  }

  @Test fun preRollKeepsTheNewestWindowOldestFirst() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.feedPreroll(bytes(1, 2, 3, 4, 5, 6), 6)
    buf.feedPreroll(bytes(7, 8, 9, 10), 4) // 10 bytes into an 8-byte ring: 1,2 fall off
    buf.trigger()
    assertArrayEquals(bytes(3, 4, 5, 6, 7, 8, 9, 10), buf.pcm())
  }

  @Test fun commandFollowsThePreRollInOrder() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.feedPreroll(bytes(1, 2), 2)
    buf.trigger()
    buf.feedCommand(bytes(3, 4, 5, 6), 4)
    buf.feedCommand(bytes(7, 8), 2)
    assertArrayEquals(bytes(1, 2, 3, 4, 5, 6, 7, 8), buf.pcm())
  }

  @Test fun preRollStopsAbsorbingOnceRecording() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.feedPreroll(bytes(1, 2), 2)
    buf.trigger()
    buf.feedPreroll(bytes(9, 9), 2) // ignored after the trigger
    buf.feedCommand(bytes(3, 4), 2)
    assertArrayEquals(bytes(1, 2, 3, 4), buf.pcm())
  }

  @Test fun feedCommandBeforeTriggerIsIgnored() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.feedCommand(bytes(3, 4), 2)
    assertArrayEquals(ByteArray(0), buf.pcm())
  }

  @Test fun commandStopsAtTheCapAndFlagsFull() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 8)
    buf.feedPreroll(bytes(1, 2, 3, 4), 4)
    buf.trigger() // 4 bytes of pre-roll, 4 of room left in the 8-byte cap
    assertFalse(buf.full())
    buf.feedCommand(ramp(10, 10), 10) // only 4 fit
    assertTrue(buf.full())
    assertArrayEquals(bytes(1, 2, 3, 4, 10, 11, 12, 13), buf.pcm())
    buf.feedCommand(bytes(99, 99), 2) // past the cap: dropped
    assertArrayEquals(bytes(1, 2, 3, 4, 10, 11, 12, 13), buf.pcm())
  }

  @Test fun aPreRollLargerThanTheCapIsTrimmedToTheNewestCapBytes() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 4)
    buf.feedPreroll(bytes(1, 2, 3, 4, 5, 6, 7, 8), 8)
    buf.trigger() // pre-roll (8) > cap (4): keep the newest 4
    assertArrayEquals(bytes(5, 6, 7, 8), buf.pcm())
    assertTrue(buf.full())
  }

  @Test fun commandClampsToWholeSamples() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.trigger()
    buf.feedCommand(bytes(1, 2, 3), 3) // odd length: only the first whole sample survives
    assertArrayEquals(bytes(1, 2), buf.pcm())
  }

  @Test fun triggerIsIdempotent() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.feedPreroll(bytes(1, 2), 2)
    buf.trigger()
    buf.feedCommand(bytes(3, 4), 2)
    buf.trigger() // a second trigger must not wipe the captured command
    assertArrayEquals(bytes(1, 2, 3, 4), buf.pcm())
  }

  @Test fun pcmIsACopyAndDoesNotExposeInternalState() {
    val buf = NogapBuffer(prerollCapacityBytes = 8, capBytes = 64)
    buf.trigger()
    buf.feedCommand(bytes(3, 4), 2)
    val first = buf.pcm()
    first[0] = 99
    assertArrayEquals(bytes(3, 4), buf.pcm())
  }

  // ---- speech prefix (the VAD handoff decision) ------------------------------------------------------------------

  private val frameBytes = NogapVad.FRAME_BYTES

  private fun speechFrame(amp: Int = 8_000): ByteArray = ByteArray(frameBytes) { i ->
    val s = i / 2
    val v = if ((s / 8) % 2 == 0) amp else -amp
    if (i % 2 == 0) (v and 0xFF).toByte() else (v shr 8).toByte()
  }

  private fun silenceFrame() = ByteArray(frameBytes)

  @Test fun speechPrefixIsEmptyBeforeTrigger() {
    val buf = NogapBuffer()
    assertArrayEquals(ByteArray(0), buf.speechPrefix())
  }

  @Test fun commandStartIsThePreRollLength() {
    val buf = NogapBuffer()
    buf.feedPreroll(speechFrame(), frameBytes)
    buf.trigger()
    assertEquals(frameBytes, buf.commandStart())
  }

  @Test fun speechPrefixIsEmptyWhenOnlySilenceFollowsTheWakeWord() {
    val buf = NogapBuffer()
    buf.feedPreroll(speechFrame(), frameBytes) // the wake word
    buf.trigger()
    repeat(8) { buf.feedCommand(silenceFrame(), frameBytes) } // ~160 ms of room noise, no command
    assertArrayEquals(ByteArray(0), buf.speechPrefix())
  }

  @Test fun speechPrefixForwardsTheCommandWhenSpeechFollows() {
    val buf = NogapBuffer()
    buf.feedPreroll(speechFrame(), frameBytes) // the wake word
    buf.trigger()
    repeat(5) { buf.feedCommand(speechFrame(), frameBytes) } // the command
    repeat(12) { buf.feedCommand(silenceFrame(), frameBytes) } // trailing silence, beyond the trail pad, to be trimmed

    val prefix = buf.speechPrefix()
    assertTrue(prefix.isNotEmpty())
    assertTrue("trailing silence must be trimmed", prefix.size < buf.pcm().size)
  }
}
