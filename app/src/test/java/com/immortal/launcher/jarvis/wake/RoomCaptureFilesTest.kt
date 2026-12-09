/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The listen-only recorder writes valid WAVs and can never fill the Portal. */
class RoomCaptureFilesTest {
  @Test fun theHeaderDescribes16kMono16bitPcm() {
    val h = ByteBuffer.wrap(RoomCaptureFiles.wavHeader(32_000)).order(ByteOrder.LITTLE_ENDIAN)
    assertEquals("RIFF", String(RoomCaptureFiles.wavHeader(0), 0, 4))
    assertEquals(36 + 32_000, h.getInt(4))
    assertEquals(1, h.getShort(22).toInt())         // mono
    assertEquals(16_000, h.getInt(24))              // sample rate
    assertEquals(16, h.getShort(34).toInt())        // bits
    assertEquals(32_000, h.getInt(40))              // data bytes
  }

  @Test fun itStopsAtTheCapOrWhenThePortalIsLowOnSpace() {
    val gb = 1024L * 1024 * 1024
    assertTrue(RoomCaptureFiles.hasRoom(usedBytes = 1 * gb, freeBytes = 8 * gb))
    assertFalse(RoomCaptureFiles.hasRoom(usedBytes = 6 * gb, freeBytes = 8 * gb))
    assertFalse(RoomCaptureFiles.hasRoom(usedBytes = 1 * gb, freeBytes = 2 * gb))
  }

  @Test fun recordNeverRunsAWakeEngine() {
    assertFalse(WakeEngineChoice.owwOn(buildFlag = true, choice = "record"))
  }
}
