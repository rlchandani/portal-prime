/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Messages and a critical takeover on one screen, through the real [CriticalTakeover]. */
class NotifyTurnsTest {
  private val device = AlarmTestDevice()
  private val household = ScreenOwner.cards
  private val overlay = CriticalTakeover.messages
  private var timeMs = 0L
  private var hostUp = true
  private var onScreen: String? = null
  private val shown = mutableListOf<String>()
  private val posted = ArrayDeque<() -> Unit>()

  private val turns = NotifyTurns(object : NotifyTurns.Screen {
    override val ready get() = hostUp
    override fun draw(item: NotifyWaiting.Item): Boolean {
      assertTrue("drawn over a critical alert", !CriticalTakeover.up)
      if (!hostUp) return false
      onScreen = item.spec.title; shown += item.spec.title
      return true
    }
    override fun clear() { onScreen = null }
    override fun soon(block: () -> Unit) { posted += block }
  }, now = { timeMs })

  @Before fun start() { reset(); CriticalTakeover.messages = { turns } }
  @After fun reset() {
    ScreenOwner.cards = emptyList(); CriticalTakeover.set(null, false)
    ScreenOwner.cards = household; CriticalTakeover.messages = overlay
  }

  private fun message(title: String) =
      turns.offer(NotifyWaiting.Item(NotifyPayload.parse("""{"title":"$title","duration":6}""")!!, null, timeMs))
  private fun critical(up: Boolean) {
    CriticalTakeover.set(null, up)
    while (posted.isNotEmpty()) posted.removeFirst()()
  }
  /** Lets every message have its time. */
  private fun finish() { while (onScreen != null) turns.ended() }

  @Test fun aMessageDuringACriticalAlertWaitsForItsEnd() = device.use {
    critical(true); message("a"); message("b")
    assertEquals(null, onScreen)
    critical(false)
    assertEquals("a", onScreen)
    finish()
    assertEquals(listOf("a", "b"), shown)
  }

  @Test fun theMessageOnScreenStepsAsideAndComesBack() = device.use {
    message("a"); critical(true)
    assertEquals("it would cover the alert's buttons", null, onScreen)
    critical(false)
    assertEquals("a", onScreen)
  }

  @Test fun aNewerMessageOnlyInterruptsOneThatWaited() = device.use {
    critical(true); message("waited"); critical(false)
    message("new"); finish()
    assertEquals(listOf("waited", "new", "waited"), shown)
    message("x"); message("y"); finish()
    assertEquals("others are replaced, as before", listOf("x", "y"), shown.takeLast(2))
  }

  @Test fun theNoteAfterACallHasItsWholeTime() = device.use {
    message("old")
    turns.offer(NotifyWaiting.Item(NotifyPayload.parse("""{"title":"note","duration":15}""")!!, null, timeMs, keep = true))
    assertEquals("note", onScreen)
    message("new"); message("newer")
    assertEquals("a newer message waits for it", "note", onScreen)
    finish()
    assertEquals("and none is lost to it", listOf("old", "note", "old", "new", "newer"), shown)
  }

  @Test fun aMessageOutlastsAlertsThatFollowOneAnother() = device.use {
    message("covered"); critical(true); message("a")
    timeMs = 50 * 60_000L; critical(false); finish()
    assertEquals(listOf("covered", "covered", "a"), shown)
    critical(true); message("b"); timeMs += 60 * 60_000L; critical(false)
    assertEquals("an hour is old news", null, onScreen)
  }

  @Test fun waitingMessagesSurviveTheScreenServiceGoingAway() = device.use {
    critical(true); message("a"); hostUp = false; critical(false)
    assertEquals(null, onScreen)
    hostUp = true; turns.hostUp()
    assertEquals("a", onScreen)
    turns.hostLost(); turns.hostUp()
    assertEquals("a", onScreen)
  }

  @Test fun theRealOverlayIsTheOneThatStepsAside() = assertSame(NotificationOverlay.turns, overlay())
}
