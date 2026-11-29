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
  @Test fun theSequenceIsFourContinuousTakesHeyJarvisJarvisNearMissRoom() {
    val prompts = WakeCapturePlan.prompts()
    val jarvis = prompts.filter { it.kind == CaptureKind.WAKE && it.phrase == "Jarvis" }
    val heyJarvis = prompts.filter { it.kind == CaptureKind.WAKE && it.phrase == "Hey Jarvis" }
    val negatives = prompts.filter { it.kind == CaptureKind.NEGATIVE }
    val room = prompts.filter { it.kind == CaptureKind.ROOM }
    assertEquals(1, heyJarvis.size)
    assertEquals(1, jarvis.size)
    assertEquals(1, negatives.size)
    assertEquals(1, room.size)
    // Hey Jarvis leads (the primary wake phrase); room sound is the last, passive take.
    assertEquals("Hey Jarvis", prompts.first().phrase)
    assertEquals(CaptureKind.ROOM, prompts.last().kind)
  }

  @Test fun everyPromptIdIsUnique() {
    val ids = WakeCapturePlan.prompts().map { it.id }
    assertEquals(ids.size, ids.toSet().size)
  }

  @Test fun wakeTakesAreTheLongContinuousWindow() {
    val prompts = WakeCapturePlan.prompts()
    // Each wake take is a long continuous capture (owner repeats and taps Done), not a 2 s window.
    prompts.filter { it.kind == CaptureKind.WAKE }.forEach {
      assertEquals(WakeCapturePlan.WAKE_CAPTURE_MS, it.captureMs)
    }
    assertEquals(WakeCapturePlan.ROOM_CAPTURE_MS, prompts.last().captureMs)
  }

  @Test fun clipBytesMatchesPcmMathPlusHeader() {
    // 2 s of 16 kHz mono 16-bit = 16000*2*2 = 64000 bytes + 44 header.
    assertEquals(64_000L + WakeCaptureWriter.WAV_HEADER_BYTES, WakeCapturePlan.clipBytes(2_000L))
  }

  @Test fun quotaStopsBeforeCrossingTheCap() {
    val clip = WakeCapturePlan.clipBytes(WakeCapturePlan.WAKE_CAPTURE_MS)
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
