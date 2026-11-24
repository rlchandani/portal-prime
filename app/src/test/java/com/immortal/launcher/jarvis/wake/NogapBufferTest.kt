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
}
