/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.log10

/**
 * The trailing, windowed pre-AGC RMS that feeds [WakeFireGate]. It reports the input energy at the moment of a
 * trigger (last few frames), not the whole session, and drops the oldest frames once the window is full.
 */
class WakeWindowLevelTest {
  /** One frame of [samples] 16-bit samples all at constant amplitude [amp] (little-endian). */
  private fun frame(amp: Int, samples: Int = 160) = ByteArray(samples * 2).also { out ->
    for (i in 0 until samples) {
      out[2 * i] = amp.toByte()
      out[2 * i + 1] = (amp shr 8).toByte()
    }
  }

  /** dBFS of a constant-amplitude frame: RMS == amplitude for a constant signal. */
  private fun dbfsOf(amp: Int) = 20 * log10(amp.toDouble() / 32_768.0)

  @Test fun emptyWindowHasNoLevel() {
    assertNull(WakeWindowLevel(maxFrames = 3).dbfs)
  }

  @Test fun digitalSilenceHasNoLevel() {
    val level = WakeWindowLevel(maxFrames = 3).add(frame(0), 320)
    assertNull(level.dbfs)
  }

  @Test fun constantAmplitudeGivesExpectedDbfs() {
    val level = WakeWindowLevel(maxFrames = 3).add(frame(3277), 320) // 3277/32768 ≈ 0.1 → -20 dBFS
    assertNotNull(level.dbfs)
    assertEquals(dbfsOf(3277), level.dbfs!!, 0.01)
  }

  @Test fun onlyTheMostRecentFramesCount() {
    // maxFrames=1: a loud frame then a quiet frame — the window reports only the quiet one.
    val level = WakeWindowLevel(maxFrames = 1)
        .add(frame(16_000), 320)
        .add(frame(100), 320)
    assertEquals(dbfsOf(100), level.dbfs!!, 0.01)
  }

  @Test fun windowAveragesAcrossRetainedFrames() {
    // Two equal-amplitude frames in a 2-frame window: RMS equals that amplitude.
    val level = WakeWindowLevel(maxFrames = 2)
        .add(frame(6554), 320)
        .add(frame(6554), 320)
    assertEquals(dbfsOf(6554), level.dbfs!!, 0.01)
  }

  @Test fun oldestFramesFallOffOnceFull() {
    // Fill a 2-frame window with loud, then push two quiet frames: the loud pair must be gone.
    val level = WakeWindowLevel(maxFrames = 2)
        .add(frame(16_000), 320)
        .add(frame(16_000), 320)
        .add(frame(200), 320)
        .add(frame(200), 320)
    assertEquals(dbfsOf(200), level.dbfs!!, 0.01)
  }

  @Test fun addingNeverMutatesThePreviousWindow() {
    val before = WakeWindowLevel(maxFrames = 2).add(frame(1000), 320)
    val snapshot = before.dbfs
    before.add(frame(16_000), 320)
    assertEquals(snapshot!!, before.dbfs!!, 0.0)
  }

  @Test fun maxFramesBelowOneStillKeepsTheLatestFrame() {
    val level = WakeWindowLevel(maxFrames = 0).add(frame(3277), 320)
    assertEquals(dbfsOf(3277), level.dbfs!!, 0.01)
  }
}
