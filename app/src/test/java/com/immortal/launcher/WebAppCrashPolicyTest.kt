/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.*
import org.junit.Test

class WebAppCrashPolicyTest {
  private val page = "https://fixture/page"

  @Test fun theShownPageThatDiedIsReported() {
    assertTrue(WebAppCrashPolicy().viewGone(current = true, closing = false))
  }

  @Test fun anOldViewOrOneOfAClosingScreenIsOnlyCleanedUp() {
    val crash = WebAppCrashPolicy()
    assertFalse(crash.viewGone(current = false, closing = false))
    assertFalse(crash.viewGone(current = true, closing = true))
    assertFalse("nothing is stopped, so nothing can be asked for", crash.askAgain())
    assertFalse(crash.tryRestart(foreground = true))
  }

  @Test fun nothingReloadsUntilSomebodyAsks() {
    val crash = WebAppCrashPolicy()
    crash.viewGone(current = true, closing = false)
    // Every return to the screen asks whether a page should be opened.
    repeat(3) { assertFalse(crash.tryRestart(foreground = true)) }
    assertTrue(crash.askAgain())
    assertTrue(crash.tryRestart(foreground = true))
  }

  @Test fun oneTapOpensOnePage() {
    val crash = WebAppCrashPolicy()
    crash.viewGone(current = true, closing = false)
    assertTrue(crash.askAgain())
    assertFalse("a second tap", crash.askAgain())
    assertTrue(crash.tryRestart(foreground = true))
    assertFalse(crash.tryRestart(foreground = true))
    assertFalse("it runs again", crash.askAgain())
  }

  @Test fun askedInTheBackgroundItWaitsForTheScreen() {
    val crash = WebAppCrashPolicy()
    crash.viewGone(current = true, closing = false)
    crash.askAgain()
    assertFalse(crash.tryRestart(foreground = false))
    assertTrue(crash.tryRestart(foreground = true))
  }

  @Test fun aPageThatDiesAgainAtOnceNeedsAnotherTap() {
    val crash = WebAppCrashPolicy()
    repeat(3) {
      assertTrue(crash.viewGone(current = true, closing = false))
      assertFalse(crash.tryRestart(foreground = true))
      assertTrue(crash.askAgain())
      assertTrue(crash.tryRestart(foreground = true))
    }
  }

  @Test fun openingAStoppedPageAgainMakesANewViewForEitherAddress() {
    for (other in listOf(false, true)) {
      val crash = WebAppCrashPolicy()
      crash.viewGone(current = true, closing = false)
      assertEquals(WebAppCrashPolicy.Opening.NEW_VIEW, crash.opened(otherAddress = other))
      assertTrue("without another tap", crash.tryRestart(foreground = true))
      assertFalse("only once", crash.tryRestart(foreground = true))
    }
  }

  @Test fun openingAPageThatRunsLoadsOnlyAnotherAddress() {
    val crash = WebAppCrashPolicy()
    assertEquals(WebAppCrashPolicy.Opening.NOTHING, crash.opened(otherAddress = false))
    assertEquals(WebAppCrashPolicy.Opening.LOAD, crash.opened(otherAddress = true))
    assertFalse(crash.tryRestart(foreground = true))
  }

  @Test fun openedTwiceBeforeTheNewViewIsThereItIsMadeOnce() {
    val crash = WebAppCrashPolicy()
    crash.viewGone(current = true, closing = false)
    crash.opened(otherAddress = false)
    assertEquals(WebAppCrashPolicy.Opening.NOTHING, crash.opened(otherAddress = false))
    assertEquals("the waiting view takes the new address", WebAppCrashPolicy.Opening.LOAD, crash.opened(otherAddress = true))
    assertTrue(crash.tryRestart(foreground = true))
    assertFalse(crash.tryRestart(foreground = true))
  }

  // --- what is on the screen ---

  @Test fun aPageThatDiesWhileLoadingCanNotBeRevealedAnyMore() {
    val gate = WebAppContentRevealGate()
    gate.request(page, null)
    assertTrue("before it began", gate.crashed())
    assertNull(gate.capture(page, page))
    gate.request(page, null, force = true); gate.started(page)
    val waiting = gate.capture(page, page)!!
    assertTrue("while it loads", gate.crashed())
    assertFalse(gate.complete(waiting))
    assertNull(gate.capture(page, page))
    assertFalse("late callbacks of the dead page leave the message", gate.started(page))
    assertFalse(gate.fail(page, page))
  }

  @Test fun aShownPageThatDiesIsShownAgainAfterTheRetry() {
    val gate = WebAppContentRevealGate()
    gate.request(page, null); gate.started(page)
    assertTrue(gate.complete(gate.capture(page, page)!!))
    assertTrue(gate.crashed())
    // The new view has no address yet.
    assertTrue(gate.request(page, null))
    assertTrue(gate.started(page))
    assertTrue(gate.complete(gate.capture(page, page)!!))
    assertTrue("twice in a row", gate.crashed())
    assertTrue(gate.request(page, null))
  }

  @Test fun afterTheScreenClosedACrashShowsNothing() {
    val gate = WebAppContentRevealGate()
    gate.request(page, null); gate.started(page)
    gate.destroy()
    assertFalse(gate.crashed())
  }
}
