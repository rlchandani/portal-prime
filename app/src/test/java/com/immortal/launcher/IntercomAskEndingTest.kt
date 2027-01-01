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
    ending.byLeaving(app, person = true)
    assertEquals(Status.Ended(den, IntercomNight.LISTENING_STOPPED), asking.value)
    assertEquals(0, pings)
  }

  @Test fun aPageThatIsTakenAwayIsHeardToo() {
    listening()
    ending.byLeaving(app, person = false)
    assertEquals(Status.Ended(den, IntercomNight.LISTENING_STOPPED), asking.value)
    assertEquals(1, pings)
    asking.value = Status.Connecting(den, sid)
    ending.byLeaving(app, person = false)
    assertEquals("nothing was heard yet", 1, pings)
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

  @Test fun aFrameOverHomeEndsWhatThePagesInFrontRun() {
    val ended = mutableListOf<String>()
    val page = Any(); val gone = Any()
    IntercomFrame.watch(page) { ending.byLeaving(app, person = true); ended += "page" }
    IntercomFrame.watch(gone) { ended += "gone" }
    IntercomFrame.unwatch(gone)
    listening()
    IntercomFrame.came()
    IntercomFrame.unwatch(page)
    assertEquals(listOf("page"), ended)
    assertEquals(Status.Ended(den, IntercomNight.LISTENING_STOPPED), asking.value)
    IntercomFrame.came()
    assertEquals("nobody is left", 1, ended.size)
  }

  @Test fun noFrameComesByItselfWhileThisPortalListens() {
    val sessions = LanAudioSessions()
    try {
      sessions.start()
      assertEquals("a broadcast doesn't need the page", null, ScreenOwner.current())
      sessions.start(listening = true)
      assertEquals(ScreenOwner.Owner.LISTENING, ScreenOwner.current())
    } finally { sessions.stop() }
    assertEquals(null, ScreenOwner.current())
  }

  /** The dream needs a running Android: that it tells the pages is read from the source. */
  @Test fun theDreamTellsThePages() {
    fun source(name: String) = listOf("src/main/java", "app/src/main/java")
        .map { java.io.File(it, "com/immortal/launcher/$name.kt") }.first { it.exists() }.readText()
    val attached = source("PhotoDreamService").substringAfter("override fun onAttachedToWindow()").substringBefore("\n  }\n")
    assertEquals(true, "IntercomFrame.came()" in attached)
    assertEquals(true, "IntercomFrame.came()" in source("DigitalClockDreamService").substringAfter("override fun onAttachedToWindow()").substringBefore("\n  }\n"))
    assertEquals(true, "IntercomFrame.watch(" in source("ApprovedToolsAudio") && "IntercomFrame.watch(" in source("IntercomActivity"))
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
