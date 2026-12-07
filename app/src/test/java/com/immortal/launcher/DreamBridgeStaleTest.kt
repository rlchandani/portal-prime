/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A persisted handoff bridge only survives a restart while it could still be a real handoff. */
class DreamBridgeStaleTest {
  private val now = 1_796_600_000_000L

  @Test fun aRecentBridgeIsKept() {
    assertFalse(DreamPolicy.bridgeIsStale(now - 10 * 60_000L, now))
  }

  @Test fun aBridgeLeftFromTheMorningIsStale() {
    assertTrue(DreamPolicy.bridgeIsStale(now - 16 * 60 * 60_000L, now))
  }

  @Test fun noTimestampIsStale() {
    assertTrue(DreamPolicy.bridgeIsStale(0L, now))
  }
}
