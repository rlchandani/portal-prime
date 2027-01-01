/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.IntercomAskBook.Status
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito

/** Listening ends on both Portals however the page goes, and says so in the right way. */
class IntercomAskEndingTest {
  private val app: Context = Mockito.mock(Context::class.java)
  private val den = IntercomAskBook.Peer("den-id", "Den", "host")
  private val sid = "a1b2c3d4e5f60718"
  private val asking = MutableStateFlow<Status>(Status.Idle)
  private var pings = 0
  private val ending = IntercomAskEnding(asking) { pings++ }

  private fun listening() { asking.value = Status.Listening(den, sid, 0L); pings = 0 }

  @Test fun aRoomThatFallsSilentByItselfIsHeardAndRead() {
    listening()
    ending.byItself(app, "Den stopped sharing")
    assertEquals(Status.Ended(den, "Den stopped sharing"), asking.value)
    assertEquals(1, pings)
    ending.byItself(app, "again")
    assertEquals("once", 1, pings)
  }

  @Test fun leavingThePageIsReadButNotHeard() {
    listening()
    ending.byLeaving()
    assertEquals(Status.Ended(den, IntercomNight.LISTENING_STOPPED), asking.value)
    assertEquals(0, pings)
  }

  @Test fun stopNeedsNoReasonAndNoSound() {
    listening()
    ending.byHand()
    assertEquals(Status.Idle, asking.value)
    assertEquals(0, pings)
  }

  @Test fun aRoomThatWasNeverHeardMakesNoSoundWhenItFails() {
    asking.value = Status.Connecting(den, sid)
    ending.byItself(app, "Den stopped sharing")
    assertEquals(Status.Ended(den, "Den stopped sharing"), asking.value)
    assertEquals(0, pings)
  }

  private val due = mutableListOf<Pair<Long, () -> Unit>>()
  private var left = 0
  private val pages = IntercomPages { delayMs, block -> due += delayMs to block }

  private fun runDue() { due.toList().also { due.clear() }.forEach { it.second() } }

  /** What the rail does: Intercom is no pane that stays, so another tool disposes it while it is the page in front. */
  @Test fun anotherToolEndsListeningAtOnce() {
    assertEquals(listOf("lamp"), ToolsPaneRetention.afterSelection(ToolsPaneRetention.afterSelection(emptyList(), "intercom"), "lamp"))
    pages.shown()
    pages.gone(turning = false) { left++ }
    assertEquals(0L, due.single().first)
    runDue()
    assertEquals(1, left)
  }

  @Test fun turningThePortalKeepsListening() {
    pages.shown()
    pages.gone(turning = true) { left++ }
    assertEquals(IntercomPages.TURN_MS, due.single().first)
    pages.shown()
    runDue()
    assertEquals(0, left)
  }

  @Test fun aPageThatDoesNotComeBackAfterTurningEndsIt() {
    pages.shown()
    pages.gone(turning = true) { left++ }
    runDue()
    assertEquals(1, left)
  }

  /** The layout for the other shape of the screen replaces the page within one frame. */
  @Test fun aPageReplacedInTheSameFrameKeepsListening() {
    pages.shown()
    pages.gone(turning = false) { left++ }
    pages.shown()
    runDue()
    assertEquals(0, left)
  }
}
