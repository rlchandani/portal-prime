/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Listening under Jarvis's closing card, and counting tries that came close. */
class WakeUnderCardTest {
  private fun facts(hostResumed: Boolean, underCardIdle: Boolean) = WakePolicy.Facts(
      enabled = true, micPermission = true, jarvisInstalled = true, modelReady = true, screenInteractive = true,
      dreaming = false, hostResumed = hostResumed, underCardIdle = underCardIdle, callActive = false, systemCall = false,
      micMuted = false, cameraInUse = false, micClaimed = false, handingOff = false, muted = false)

  @Test fun jarvisClosingCountdownListens() {
    assertEquals(WakePolicy.Decision.Listen, WakePolicy.decide(facts(hostResumed = false, underCardIdle = true)))
  }

  @Test fun anotherAppInFrontStillPauses() {
    assertEquals(WakePolicy.Decision.Pause(WakePolicy.Reason.NOT_IN_FRONT),
        WakePolicy.decide(facts(hostResumed = false, underCardIdle = false)))
  }

  @Test fun aNearMissReportsItsPeakOnceTheBumpPasses() {
    val n = WakeNearMiss()
    assertNull(n.feed(0.5f, 0.8f)); assertNull(n.feed(0.74f, 0.8f)); assertNull(n.feed(0.3f, 0.8f))
    assertEquals(0.74f, n.feed(0.1f, 0.8f)!!, 0.0001f)
    assertNull(n.feed(0.05f, 0.8f))
  }

  @Test fun aBumpThatFiredIsNotANearMiss() {
    val n = WakeNearMiss()
    n.feed(0.6f, 0.8f); n.clear()
    assertNull(n.feed(0.1f, 0.8f))
    n.feed(0.85f, 0.8f)
    assertNull(n.feed(0.1f, 0.8f)) // peaked above the threshold: a fire, not a miss
  }
}
