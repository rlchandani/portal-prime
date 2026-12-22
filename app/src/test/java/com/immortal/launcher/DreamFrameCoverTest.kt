/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only one photo frame works at a time: the dream's own frame pauses one still resumed underneath. */
class DreamFrameCoverTest {
  private val dream = Any()
  private val next = Any()

  @After fun reset() { DreamFrameCover.gone(dream); DreamFrameCover.gone(next) }

  @Test fun aStartedFrameStopsWhileADreamShowsItsOwnAndResumesAfter() {
    val seen = ArrayList<Boolean>()
    val host = { seen += DreamFrameCover.hostActive(started = true, interactive = true, photoShown = true); Unit }
    DreamFrameCover.observe(host)
    try {
      DreamFrameCover.shown(dream)
      DreamFrameCover.gone(dream)
      assertEquals(listOf(false, true), seen)
    } finally { DreamFrameCover.stopObserving(host) }
    DreamFrameCover.shown(dream)
    assertEquals("no calls after leaving", 2, seen.size)
  }

  @Test fun aLateDetachOfAnOlderDreamDoesNotUncoverTheFrame() {
    DreamFrameCover.shown(dream)
    DreamFrameCover.shown(next)
    DreamFrameCover.gone(dream)
    assertTrue(DreamFrameCover.covering)
    DreamFrameCover.gone(next)
    assertFalse(DreamFrameCover.covering)
  }

  @Test fun aFrameStillLoadingItsFirstPhotoCarriesOnUnderTheDream() {
    DreamFrameCover.shown(dream)
    assertTrue(DreamFrameCover.hostActive(started = true, interactive = true, photoShown = false))
    assertFalse(DreamFrameCover.hostActive(started = false, interactive = true, photoShown = false))
  }

  @Test fun aStoppedOrDarkHostStaysIdle() {
    assertFalse(DreamFrameCover.hostActive(started = false, interactive = true, photoShown = true))
    assertFalse(DreamFrameCover.hostActive(started = true, interactive = false, photoShown = true))
    assertTrue(DreamFrameCover.hostActive(started = true, interactive = true, photoShown = true))
  }
}
