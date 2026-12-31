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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsOpenRequestTest {
  @After fun tearDown() {
    ToolsOpenRequest.take()
    ToolsOpenRequest.voice("stories", false)
  }

  private fun target(id: String = "notes", open: String? = null, inUse: Boolean = false, hidden: Boolean = false,
      advanced: Boolean = false) = ToolsOpenRequest.target(id, open, inUse, hidden, advanced)

  private fun timer(state: SharedTimerState) = SharedTimer("a", "Timer", "Room", "p", 60_000, 60_000, 60_000, state, 1, "p", 0)

  @Test fun aRequestIsUsedUpByTheFirstOneWhoTakesIt() {
    assertNull(ToolsOpenRequest.take())
    ToolsOpenRequest.ask("notes")
    assertEquals("notes", ToolsOpenRequest.asked.value)
    assertEquals("notes", ToolsOpenRequest.take())
    assertNull(ToolsOpenRequest.asked.value)
    assertNull(ToolsOpenRequest.take())
  }

  @Test fun itOpensFromTheLibraryAndFromAnIdleTool() {
    assertEquals("notes", target())
    assertEquals("notes", target(open = "converter"))
    assertNull("already open", target(open = "notes"))
  }

  @Test fun itLeavesAToolInUseAHiddenAndAnUnknownOneAlone() {
    assertNull(target(open = "timers", inUse = true))
    assertNull(target(hidden = true))
    assertNull(target(id = "no-such-tool"))
    assertNull(target(id = "speed"))
    assertEquals("speed", target(id = "speed", advanced = true))
  }

  @Test fun aTimerCountsOnlyWhileItGoesAndOnlyOnItsOwnPage() {
    listOf(SharedTimerState.RUNNING, SharedTimerState.PAUSED, SharedTimerState.RINGING)
        .forEach { assertTrue(ToolsOpenRequest.inUse("timers", listOf(timer(it)))) }
    assertFalse(ToolsOpenRequest.inUse("timers", listOf(timer(SharedTimerState.DONE))))
    assertFalse(ToolsOpenRequest.inUse("timers", emptyList()))
    assertFalse(ToolsOpenRequest.inUse("converter", listOf(timer(SharedTimerState.RUNNING))))
    assertFalse(ToolsOpenRequest.inUse(null, listOf(timer(SharedTimerState.RUNNING))))
  }

  @Test fun aStoryCountsWhileItIsReadAloud() {
    assertFalse(ToolsOpenRequest.inUse("stories", emptyList()))
    ToolsOpenRequest.voice("stories", true)
    assertTrue(ToolsOpenRequest.inUse("stories", emptyList()))
    ToolsOpenRequest.voice("notes", false)
    assertTrue("another page's end is not this one's", ToolsOpenRequest.inUse("stories", emptyList()))
    ToolsOpenRequest.voice("stories", false)
    assertFalse(ToolsOpenRequest.inUse("stories", emptyList()))
  }
}
