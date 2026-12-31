/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.*
import org.junit.Test

class MusicSessionLeaseTest {
  @Test fun unopenedSessionDoesNotObserve() {
    assertFalse(MusicSessionLease(120_000).shouldObserve(0))
  }

  @Test fun remoteRefreshExtendsTheLease() {
    val lease = MusicSessionLease(120_000)
    repeat(30) { lease.touchRemote(it * 1_000L) }
    assertTrue(lease.shouldObserve(148_999))
    assertFalse(lease.shouldObserve(149_000))
    assertEquals(1L, lease.idleDelayMs(148_999))
    assertEquals(0L, lease.idleDelayMs(500_000))
  }
}
