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

class WakePeerLogTest {
  private val day = 86_400_000L

  @Test fun `no peer has ever claimed a wake - nobody to wait for`() =
      assertFalse(WakePeerLog.anyRecent(emptyMap(), now = 100 * day))

  @Test fun `a peer that claimed within the horizon is waited for`() =
      assertTrue(WakePeerLog.anyRecent(mapOf("living" to 95 * day), now = 100 * day))

  @Test fun `a peer silent for longer than the horizon is no longer waited for`() =
      assertFalse(WakePeerLog.anyRecent(mapOf("living" to 100 * day - WakePeerLog.HORIZON_MS - 1), now = 100 * day))

  @Test fun `a clock that jumped backwards still counts the peer`() =
      assertTrue(WakePeerLog.anyRecent(mapOf("living" to 101 * day), now = 100 * day))

  @Test fun `seen returns a new map with the latest claim and leaves the old one untouched`() {
    val before = mapOf("living" to 1L)
    val after = WakePeerLog.seen(before, "office", 5L)
    assertEquals(mapOf("living" to 1L), before)
    assertEquals(mapOf("living" to 1L, "office" to 5L), after)
    assertEquals(9L, WakePeerLog.seen(after, "living", 9L)["living"])
  }

  @Test fun `blank peer ids are ignored`() = assertEquals(emptyMap<String, Long>(), WakePeerLog.seen(emptyMap(), " ", 5L))
}
