/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoomLookFixtures.at
import com.immortal.launcher.RoomLookFixtures.fine
import com.immortal.launcher.RoomLookFixtures.pairing
import com.immortal.launcher.RoomLookFixtures.person
import com.immortal.launcher.RoomLookFixtures.repository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A press while the system screensaver shows our photos: it makes way once, or nothing happens and nothing is counted. */
class RoomLookOverDreamTest {
  private val noon = at("12:00")
  private val gate = RoomLookGate(repository())
  private val portal = Portal()
  private val logged = mutableListOf<String>()
  private val overDream = RoomLookOverDream(portal, { portal.nowMs }, { portal.wait(it) }) { logged += it }

  private inner class Portal : RoomLookOverDream.Screen {
    var nowMs = 0L
    var dream = true
    var facts = fine
    var handsOver = true
    /** When the photo screen is in front; null: never. */
    var readyAtMs: Long? = 400L
    var whileWaiting: suspend () -> Unit = {}
    val calls = mutableListOf<String>()

    suspend fun wait(ms: Long) { nowMs += ms; whileWaiting() }
    override suspend fun dreaming() = dream
    override suspend fun refusal() = RoomLookOnPress.wouldRefuse(gate, noon, facts, remoteQuiet = true)
    override suspend fun handOver(): Boolean { calls += "handOver"; return handsOver }
    override suspend fun ready(): Boolean = (readyAtMs?.let { nowMs >= it } == true).also { if (it) dream = false }
    override suspend fun giveUp() { calls += "giveUp" }
  }

  private fun allow() {
    assertNull(gate.pair(pairing, person))
    assertNull(gate.allow(RoomLookTime.ONE_HOUR, noon, person, fine))
  }

  private fun madeWay() = runBlocking { overDream.madeWay() }

  /** A counted request would make the next one in the same minute refuse. */
  private fun assertNothingCounted() = assertNull(gate.wouldRefuse(noon, fine))

  @Test fun withoutOurDreamNothingIsAskedOrStarted() {
    portal.dream = false
    portal.facts = fine.copy(inCall = true) // the usual path says so itself
    assertTrue(madeWay())
    assertEquals(emptyList<String>(), portal.calls + logged)
  }

  @Test fun theDreamMakesWayAndTheUsualPathDecides() {
    allow()
    assertTrue(madeWay())
    assertEquals(listOf("handOver"), portal.calls)
    assertEquals(400L, portal.nowMs)
    assertNothingCounted()
    assertTrue(RoomLookOnPress.begin(gate, noon, fine, remoteQuiet = true) is RoomLookStart.Go)
  }

  @Test fun everyReasonOfAPressStillRefusesBeforeAnythingMoves() {
    assertFalse("not paired", madeWay())
    allow()
    val reasons = mapOf(fine.copy(cameraGranted = false) to RoomLookRefusal.NO_CAMERA_PERMISSION,
        fine.copy(inFront = false) to RoomLookRefusal.NOT_IN_FRONT, fine.copy(screenAwake = false) to RoomLookRefusal.SCREEN_NOT_AWAKE,
        fine.copy(screenBright = false) to RoomLookRefusal.SCREEN_DIM, fine.copy(inCall = true) to RoomLookRefusal.IN_CALL,
        fine.copy(jarvisTalking = true) to RoomLookRefusal.JARVIS, fine.copy(alarm = true) to RoomLookRefusal.ALARM,
        fine.copy(kidsMode = true) to RoomLookRefusal.KIDS_MODE, fine.copy(guestMode = true) to RoomLookRefusal.GUEST_MODE,
        fine.copy(recognitionPaused = true) to RoomLookRefusal.RECOGNITION_PAUSED)
    reasons.keys.forEach { portal.facts = it; assertFalse("$it", madeWay()) }
    assertEquals(listOf(RoomLookRefusal.NOT_PAIRED.code) + reasons.values.map { it.code }, logged)
    assertEquals(emptyList<String>(), portal.calls)
    assertNothingCounted()
  }

  @Test fun theLimitsAndTheRemoteRefuseWithoutAHandover() {
    allow()
    val ticket = (gate.begin(noon, fine) as RoomLookStart.Go).ticket
    assertFalse(madeWay())
    gate.finished(ticket)
    assertFalse(madeWay())
    assertEquals(listOf(RoomLookRefusal.ALREADY_RUNNING.code, RoomLookRefusal.ONE_A_MINUTE.code), logged)
    assertEquals(emptyList<String>(), portal.calls)
    assertEquals(RoomLookRefusal.NEEDS_PERSON, RoomLookOnPress.wouldRefuse(gate, noon, fine, remoteQuiet = false))
  }

  @Test fun askingFirstNeverCounts() {
    allow()
    repeat(30) { assertNull(gate.wouldRefuse(noon, fine)) }
    assertTrue(gate.begin(noon, fine) is RoomLookStart.Go)
  }

  @Test fun aDreamThatHasToStayStays() {
    allow()
    portal.handsOver = false
    assertFalse(madeWay())
    assertEquals(listOf(RoomLookOverDream.STAYS), logged)
    assertEquals("nothing to take back", listOf("handOver"), portal.calls)
    assertNothingCounted()
  }

  @Test fun aPhotoScreenThatDoesNotComeIsGivenUpAfterThreeSeconds() {
    allow()
    portal.readyAtMs = null
    assertFalse(madeWay())
    assertEquals(listOf("handOver", "giveUp"), portal.calls)
    assertEquals(RoomLookOverDream.WAIT_MS, portal.nowMs)
    assertEquals(listOf(RoomLookOverDream.TOO_LATE), logged)
    assertNothingCounted()
    portal.readyAtMs = 0L
    assertTrue("the next press may try again", madeWay())
  }

  @Test fun morePressesMeanwhileStartNoSecondHandover() {
    allow()
    val others = mutableListOf<Boolean>()
    portal.whileWaiting = { others += overDream.madeWay() }
    assertTrue(madeWay())
    assertTrue(others.isNotEmpty() && others.none { it })
    assertEquals(1, portal.calls.count { it == "handOver" })
  }

  @Test fun aFailureWhileWaitingIsGivenUpToo() {
    allow()
    portal.whileWaiting = { error("broken") }
    try {
      madeWay()
      fail("the press logs it")
    } catch (e: IllegalStateException) {
      assertEquals("broken", e.message)
    }
    assertEquals(listOf("handOver", "giveUp"), portal.calls)
    portal.whileWaiting = {}
    assertTrue("and holds nothing up", madeWay())
  }

  // --- what counts as "clear" and "there" -------------------------------------------------------

  private val there = RoomLookOverDream.View(dreamWindow = false, dreamReported = false,
      screen = PhotoFramePreviewActivity::class.java, finishing = false, focused = true, owned = false, card = false)

  @Test fun thePhotoScreenIsThereOnlyWhenEverythingHolds() {
    assertTrue(RoomLookOverDream.arrived(there))
    mapOf("the dream's window is up" to there.copy(dreamWindow = true),
        "Android still reports the dream" to there.copy(dreamReported = true),
        "nothing of ours is in front" to there.copy(screen = null),
        "Home is in front" to there.copy(screen = HomeActivity::class.java),
        "it is closing" to there.copy(finishing = true),
        "it has no focus" to there.copy(focused = false),
        "something else has the screen" to there.copy(owned = true),
        "a card is over it" to there.copy(card = true)).forEach { (why, view) -> assertFalse(why, RoomLookOverDream.arrived(view)) }
  }

  @Test fun aHandoverNeedsAClearScreen() {
    val dreaming = there.copy(dreamWindow = true, dreamReported = true, focused = false, screen = HomeActivity::class.java)
    fun clear(view: RoomLookOverDream.View, homeFree: Boolean = true) = RoomLookOverDream.clear(view) { homeFree }
    assertTrue("under a dream nothing has the focus", clear(dreaming))
    assertFalse("something is open on Home", clear(dreaming, homeFree = false))
    assertFalse(clear(dreaming.copy(screen = CallMessageActivity::class.java)))
    assertFalse(clear(dreaming.copy(owned = true)))
    assertFalse(clear(dreaming.copy(card = true)))
  }

  /** The screen below stays resumed under a dream, and the photo screen would cover it. */
  @Test fun workBelowTheDreamIsNotCovered() {
    fun below(screen: Class<out android.app.Activity>?, homeFree: Boolean = true) = RoomLookOverDream.mayCoverBelow(screen) { homeFree }
    assertTrue(below(null))
    assertTrue(below(PhotoFramePreviewActivity::class.java))
    assertTrue(below(HomeActivity::class.java))
    assertFalse(below(HomeActivity::class.java, homeFree = false))
    listOf(CallMessageActivity::class.java, WhosThereEnrolActivity::class.java).forEach { assertFalse(it.simpleName, below(it)) }
  }
}
