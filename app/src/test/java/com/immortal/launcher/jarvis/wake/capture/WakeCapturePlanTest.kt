/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The prompt sequence, quota and retention rules behind *Teach Jarvis your voice*. */
class WakeCapturePlanTest {
  @Test fun theSequenceHasTheTargetTakeCountsInOrder() {
    val prompts = WakeCapturePlan.prompts()
    val jarvis = prompts.filter { it.kind == CaptureKind.WAKE && it.phrase == "Jarvis" }
    val heyJarvis = prompts.filter { it.kind == CaptureKind.WAKE && it.phrase == "Hey Jarvis" }
    val negatives = prompts.filter { it.kind == CaptureKind.NEGATIVE }
    val room = prompts.filter { it.kind == CaptureKind.ROOM }
    assertEquals(WakeCapturePlan.JARVIS_TAKES, jarvis.size)
    assertEquals(WakeCapturePlan.HEY_JARVIS_TAKES, heyJarvis.size)
    assertTrue("a few near-miss negatives", negatives.size in 1..20)
    assertEquals(1, room.size)
    // Room sound is last so the owner finishes on the long passive capture.
    assertEquals(CaptureKind.ROOM, prompts.last().kind)
  }

  @Test fun everyPromptIdIsUnique() {
    val ids = WakeCapturePlan.prompts().map { it.id }
    assertEquals(ids.size, ids.toSet().size)
  }

  @Test fun wakePromptsVaryDistanceAndManner() {
    val coaching = WakeCapturePlan.prompts()
        .filter { it.kind == CaptureKind.WAKE }.map { it.coaching }.toSet()
    // More than one distinct coaching line means the cycling produced variety.
    assertTrue(coaching.size > 3)
  }

  @Test fun theRoomTakeIsTheLongOneAndWakeTakesAreTheShortWindow() {
    val prompts = WakeCapturePlan.prompts()
    assertEquals(WakeCapturePlan.TAKE_CAPTURE_MS, prompts.first().captureMs)
    assertEquals(WakeCapturePlan.ROOM_CAPTURE_MS, prompts.last().captureMs)
  }

  @Test fun clipBytesMatchesPcmMathPlusHeader() {
    // 2 s of 16 kHz mono 16-bit = 16000*2*2 = 64000 bytes + 44 header.
    assertEquals(64_000L + WakeCaptureWriter.WAV_HEADER_BYTES, WakeCapturePlan.clipBytes(2_000L))
  }

  @Test fun quotaStopsBeforeCrossingTheCap() {
    val clip = WakeCapturePlan.clipBytes(WakeCapturePlan.TAKE_CAPTURE_MS)
    assertTrue(WakeCapturePlan.hasRoomFor(currentBytes = 0, nextClipBytes = clip))
    assertTrue(WakeCapturePlan.hasRoomFor(WakeCapturePlan.QUOTA_BYTES - clip, clip))
    assertFalse(WakeCapturePlan.hasRoomFor(WakeCapturePlan.QUOTA_BYTES - clip + 1, clip))
    assertFalse(WakeCapturePlan.hasRoomFor(WakeCapturePlan.QUOTA_BYTES, clip))
  }

  @Test fun quotaBoundaryIsInclusive() {
    assertTrue(WakeCapturePlan.hasRoomFor(0, WakeCapturePlan.QUOTA_BYTES))
    assertFalse(WakeCapturePlan.hasRoomFor(0, WakeCapturePlan.QUOTA_BYTES + 1))
  }

  @Test fun retentionPicksClipsAtOrPastThirtyDays() {
    val now = 1_000_000_000_000L
    val clips = listOf(
        StoredClip("fresh.wav", 100, now - 1_000),
        StoredClip("edge.wav", 100, now - WakeCapturePlan.RETENTION_MS),      // exactly 30 days -> expired
        StoredClip("old.wav", 100, now - WakeCapturePlan.RETENTION_MS - 5_000),
        StoredClip("nearly.wav", 100, now - WakeCapturePlan.RETENTION_MS + 5_000),
    )
    val expired = WakeCapturePlan.expired(clips, now).map { it.name }.toSet()
    assertEquals(setOf("edge.wav", "old.wav"), expired)
  }
}
