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

class WakeCpuTest {
  @Test fun `thread CPU over wall time is a percent of one core`() =
      assertEquals(11.0, WakeCpu.percent(cpuNanos = 6_600_000_000L, wallMs = 60_000L)!!, 1e-9)

  @Test fun `no elapsed wall time gives no reading`() = assertNull(WakeCpu.percent(cpuNanos = 5L, wallMs = 0L))

  @Test fun `a negative CPU delta (counter reset) gives no reading`() = assertNull(WakeCpu.percent(cpuNanos = -1L, wallMs = 60_000L))

  @Test fun `a window is due after the sampling interval`() {
    assertEquals(false, WakeCpu.due(nowMs = 59_999L, sinceMs = 0L))
    assertEquals(true, WakeCpu.due(nowMs = 60_000L, sinceMs = 0L))
  }
}
