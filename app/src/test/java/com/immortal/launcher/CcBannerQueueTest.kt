/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CcBannerQueueTest {
  private fun alert(id: String, severity: CcSeverity = CcSeverity.INFO) =
      CcAlert(id, severity, CcKind.APPLIANCE, "sensor.$id", id, "", 1L, CcAlertAction.DISMISS, null)
  private fun item(id: String, at: Long = 0L) = CcBannerQueue.Item(alert(id), offeredMs = at)
  private val info = CcBannerSlot.Showing(CcSeverity.INFO, preview = false)

  @Test fun onlyInfoWaitsAndOnlyBehindARealAlert() {
    assertTrue(CcBannerQueue.waits(info, alert("dryer")))
    assertTrue(CcBannerQueue.waits(info.copy(severity = CcSeverity.CRITICAL), alert("dryer")))
    assertFalse(CcBannerQueue.waits(null, alert("dryer")))
    assertFalse(CcBannerQueue.waits(info.copy(preview = true), alert("dryer")))
    assertFalse(CcBannerQueue.waits(info, alert("door", CcSeverity.WARNING)))
  }

  @Test fun waitingBannersComeInOrderOnceEach() {
    val (first, rest) = CcBannerQueue().add(item("dryer")).add(item("oven")).add(item("oven")).next(20_000L)
    assertEquals("dryer", first?.alert?.id)
    val (second, empty) = rest.next(40_000L)
    assertEquals("oven", second?.alert?.id)
    assertNull(empty.next(60_000L).first)
  }

  @Test fun oldNewsIsDroppedAndTheQueueIsBounded() {
    assertNull(CcBannerQueue().add(item("dryer")).next(CcBannerQueue.MAX_WAIT_MS).first)
    val many = (0 until 10).fold(CcBannerQueue()) { q, i -> q.add(item("$i")) }
    assertEquals(CcBannerQueue.MAX, many.waiting.size)
  }
}
