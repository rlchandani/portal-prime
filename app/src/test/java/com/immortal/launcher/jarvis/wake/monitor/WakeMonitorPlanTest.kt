/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.monitor

import com.immortal.launcher.jarvis.wake.capture.StoredClip
import com.immortal.launcher.jarvis.wake.capture.WakeCaptureWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The probe, rising-edge, quota and retention rules behind wake-monitor (dry-run) mode. */
class WakeMonitorPlanTest {
  @Test fun theProbeSitsWellBelowTheModelCutoff() {
    // A deliberately low probe so the trial sees the whole conversation envelope, not only real-cutoff crossings.
    assertTrue(WakeMonitorPlan.PROBE_CUTOFF < 0.5f)
  }

  @Test fun wouldFireIsInclusiveAtTheProbe() {
    assertFalse(WakeMonitorPlan.wouldFire(0.39f))
    assertTrue(WakeMonitorPlan.wouldFire(WakeMonitorPlan.PROBE_CUTOFF))
    assertTrue(WakeMonitorPlan.wouldFire(0.80f))
  }

  @Test fun risingEdgeFiresOnceAsScoreClimbsThroughTheProbe() {
    // Below -> at/above the probe is a candidate; staying above is not another one.
    assertTrue(WakeMonitorPlan.isRisingEdge(previousMean = 0.30f, mean = 0.45f))
    assertFalse("already above: no new snippet", WakeMonitorPlan.isRisingEdge(0.45f, 0.60f))
    assertFalse("stays below", WakeMonitorPlan.isRisingEdge(0.10f, 0.20f))
  }

  @Test fun risingEdgeRearmsAfterDroppingBelow() {
    assertFalse(WakeMonitorPlan.isRisingEdge(0.60f, 0.20f)) // falling: not a fire
    assertTrue(WakeMonitorPlan.isRisingEdge(0.20f, 0.55f))  // rose again: a fresh candidate
  }

  @Test fun ringCapacityIsEvenAndMatchesTheSnippetWindow() {
    // 2.5 s of 16 kHz mono 16-bit = 16000 * 2.5 * 2 = 80000 bytes.
    assertEquals(80_000, WakeMonitorPlan.ringCapacityBytes())
    assertEquals(0, WakeMonitorPlan.ringCapacityBytes() and 1)
  }

  @Test fun clipBytesAddsTheWavHeader() {
    assertEquals(80_000L + WakeCaptureWriter.WAV_HEADER_BYTES, WakeMonitorPlan.clipBytes(80_000))
  }

  @Test fun quotaStopsBeforeCrossingTheHundredMegCap() {
    val clip = WakeMonitorPlan.clipBytes(WakeMonitorPlan.ringCapacityBytes())
    assertEquals(100L * 1024 * 1024, WakeMonitorPlan.QUOTA_BYTES)
    assertTrue(WakeMonitorPlan.hasRoomFor(currentBytes = 0, nextClipBytes = clip))
    assertTrue(WakeMonitorPlan.hasRoomFor(WakeMonitorPlan.QUOTA_BYTES - clip, clip))
    assertFalse(WakeMonitorPlan.hasRoomFor(WakeMonitorPlan.QUOTA_BYTES - clip + 1, clip))
    assertFalse(WakeMonitorPlan.hasRoomFor(WakeMonitorPlan.QUOTA_BYTES, clip))
  }

  @Test fun quotaBoundaryIsInclusive() {
    assertTrue(WakeMonitorPlan.hasRoomFor(0, WakeMonitorPlan.QUOTA_BYTES))
    assertFalse(WakeMonitorPlan.hasRoomFor(0, WakeMonitorPlan.QUOTA_BYTES + 1))
  }

  @Test fun retentionPicksClipsAtOrPastSevenDays() {
    val now = 1_000_000_000_000L
    assertEquals(7L * 24 * 60 * 60 * 1000, WakeMonitorPlan.RETENTION_MS)
    val clips = listOf(
        StoredClip("fresh.wav", 100, now - 1_000),
        StoredClip("edge.wav", 100, now - WakeMonitorPlan.RETENTION_MS),      // exactly 7 days -> expired
        StoredClip("old.wav", 100, now - WakeMonitorPlan.RETENTION_MS - 5_000),
        StoredClip("nearly.wav", 100, now - WakeMonitorPlan.RETENTION_MS + 5_000),
    )
    val expired = WakeMonitorPlan.expired(clips, now).map { it.name }.toSet()
    assertEquals(setOf("edge.wav", "old.wav"), expired)
  }
}
