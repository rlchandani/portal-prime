/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parity replay reads the same WAVs the room recorder writes; livekit is chosen like any engine. */
class WakeReplayTest {
  @Test fun aRecorderWavRoundTrips() {
    val samples = shortArrayOf(0, 1, -1, 32767, -32768)
    val bytes = RoomCaptureFiles.wavHeader(samples.size * 2L) + java.nio.ByteBuffer.allocate(samples.size * 2)
        .order(java.nio.ByteOrder.LITTLE_ENDIAN).apply { samples.forEach { putShort(it) } }.array()
    assertArrayEquals(samples, WakeReplay.pcm16(bytes))
  }

  @Test fun notAWavIsRefused() {
    assertNull(WakeReplay.pcm16(ByteArray(10)))
  }

  @Test fun livekitRunsOnTheWakePathAndOffStillWins() {
    assertTrue(WakeEngineChoice.owwOn(buildFlag = false, choice = "livekit"))
    assertFalse(WakeEngineChoice.owwOn(buildFlag = true, choice = "off"))
  }
}
