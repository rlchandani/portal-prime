/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The idle photo frame closed by something other than a tap must not leave presence on "dreaming" over Home. */
class HomeFocusPresenceTest {
  private var now = 0L
  private var pending: Pair<Long, Runnable>? = null
  private var frameGone = true
  private var reports = 0
  private val presence = HomeFocusPresence(
      post = { task, ms -> pending = (now + ms) to task },
      cancel = { task -> if (pending?.second === task) pending = null },
      frameIsGone = { frameGone },
      report = { reports++ })

  private fun idle(ms: Long) {
    now += ms
    pending?.takeIf { it.first <= now }?.let { pending = null; it.second.run() }
  }

  @Test
  fun onlyAHomeWithNothingOverItEndsTheFrame() {
    fun gone(resumed: Boolean = true, focused: Boolean = true, layer: Boolean = false, pinned: Boolean = false,
        dreaming: Boolean = false) = HomeFocusPolicy.frameIsGone(resumed, focused, layer, pinned, dreaming)
    assertTrue(gone())
    assertFalse("a slow frame is opening over Home", gone(resumed = false))
    assertFalse(gone(focused = false))
    assertFalse(gone(layer = true))
    assertFalse(gone(pinned = true))
    assertFalse(gone(dreaming = true))
  }

  /** Activities can't run in these tests, so the two places that must call in are checked in the source. */
  @Test
  fun homeAndTheInWindowFrameAreWiredIn() {
    fun source(name: String) = File("src/main/java/com/immortal/launcher/$name").readText()
    val focus = source("HomeActivity.kt").substringAfter("fun onWindowFocusChanged").substringBefore("\n  }")
    assertTrue(focus.contains("focusPresence.changed(hasFocus)"))
    assertTrue(source("ScreensaverOverlay.kt").contains("BackHandler { frame.onExit?.invoke()"))
  }

  @Test
  fun homeBackInFrontReportsOnceItSettles() {
    presence.changed(true)
    idle(HomeFocusPolicy.SETTLE_MS - 1)
    assertEquals(0, reports)
    idle(1)
    assertEquals(1, reports)
  }

  @Test
  fun frameReopenedDuringTheGapReportsNothing() {
    presence.changed(true)
    idle(500)
    presence.changed(false)
    idle(HomeFocusPolicy.SETTLE_MS * 2)
    assertEquals(0, reports)
  }

  @Test
  fun frameStillUpWhenItSettlesReportsNothing() {
    frameGone = false
    presence.changed(true)
    idle(HomeFocusPolicy.SETTLE_MS)
    assertEquals(0, reports)
  }

  @Test
  fun closedHomeReportsNothing() {
    presence.changed(true)
    presence.stop()
    idle(HomeFocusPolicy.SETTLE_MS * 2)
    assertEquals(0, reports)
  }
}
