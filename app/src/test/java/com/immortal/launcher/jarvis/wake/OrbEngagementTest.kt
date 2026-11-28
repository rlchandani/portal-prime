/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locks in the orb-breathing rule that fixes the always-on idle redraw: the ring engages on a heard wake, rests the
 * moment the wake resolves, and is kept only through the post-wake warm-mic handoff — never during passive listening.
 */
class OrbEngagementTest {
  @Test
  fun engagesWhenAWakeIsHeard() {
    assertTrue(OrbEngagement.afterWakeHeard())
  }

  @Test
  fun restsWhenTheWakeResolves() {
    // Jarvis opened its card, or a clearer Portal won the arbitration.
    assertFalse(OrbEngagement.afterResolved())
  }

  @Test
  fun staysEngagedThroughThePostWakeHandoff() {
    // The warm-mic bridge right after a fire is still part of engaging this wake.
    assertTrue(OrbEngagement.afterPause(handingOff = true, current = true))
  }

  @Test
  fun restsWhenPausedForAnythingOtherThanAHandoff() {
    // A call / dream / lost or muted mic pause is not a wake — the ring must not keep breathing.
    assertFalse(OrbEngagement.afterPause(handingOff = false, current = true))
  }

  @Test
  fun aHandoffPauseNeverStartsEngagementOnItsOwn() {
    // If nothing was engaged, a handoff-flagged pause must not spuriously light the ring.
    assertFalse(OrbEngagement.afterPause(handingOff = true, current = false))
  }
}
