/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One room picture on the screen: every step, every way out, and that each way out ends the request once. */
class RoomLookSessionTest {
  private val bright = GlanceResult.DARK_LUMA + 40f
  private val dim = GlanceResult.DARK_LUMA - 1f
  private var finished = 0
  private var now = 100_000L
  private var session = RoomLookSession(now) { finished++ }

  private val step get() = session.step.value

  /** [ms] go by with a good check and a tick every 100 ms, as on the Portal. */
  private fun pass(ms: Long) = repeat((ms / 100).toInt()) {
    now += 100
    session.checked(now, null)
    session.tick(now)
  }

  private fun again() {
    finished = 0
    session = RoomLookSession(now) { finished++ }
  }

  private fun toTaking() {
    pass(RoomLookSession.COUNTDOWN_MS)
    assertEquals(RoomLookStep.Taking, step)
  }

  /** Frames of [luma] every 50 ms for [ms]; true when one was kept. */
  private fun frames(luma: Float, ms: Long = 1_500): Boolean = (1..ms / 50).any { now += 50; session.frame(now, luma) }

  private fun toPicture() {
    toTaking()
    assertTrue(frames(bright))
    assertTrue(session.taken(true, now))
  }

  private fun assertEnded(why: RoomLookEnd) {
    assertEquals(RoomLookStep.Ended(why), step)
    assertEquals(1, finished)
    // Final: nothing changes it and nothing finishes twice.
    session.stop(RoomLookEnd.NotNow)
    session.checked(now, RoomLookRefusal.IN_CALL)
    session.cameraFailed()
    session.tick(now + 1_000_000)
    assertFalse(session.frame(now, bright))
    assertFalse(session.taken(true, now))
    assertEquals(RoomLookStep.Ended(why), step)
    assertEquals(1, finished)
  }

  @Test fun itCountsFromFiveToOneThenTakes() {
    val seen = mutableListOf<Int>()
    repeat(50) {
      (step as? RoomLookStep.Countdown)?.let { if (seen.lastOrNull() != it.seconds) seen += it.seconds }
      pass(100)
    }
    assertEquals(listOf(5, 4, 3, 2, 1), seen)
    assertEquals(RoomLookStep.Taking, step)
  }

  @Test fun theCameraNeverOpensBeforeTheRoomWasChecked() {
    repeat(49) { now += 100; session.tick(now) }
    assertEquals("a slow first check has the whole countdown", RoomLookStep.Countdown(1), step)
    now += 100
    session.tick(now)
    assertEnded(RoomLookEnd.Refused(RoomLookRefusal.UNREADABLE))
  }

  @Test fun notNowEndsTheCountdownAndTheCamera() {
    pass(2_000)
    session.stop(RoomLookEnd.NotNow)
    assertEnded(RoomLookEnd.NotNow)
  }

  @Test fun aRefusingCheckEndsEveryStep() {
    val steps = mapOf<RoomLookStep, () -> Unit>(
        RoomLookStep.Countdown(3) to { pass(2_000) },
        RoomLookStep.Taking to { toTaking() },
        RoomLookStep.Keeping to { toTaking(); assertTrue(frames(bright)) },
        RoomLookStep.Picture to { toPicture() })
    steps.forEach { (wanted, reach) ->
      again()
      reach()
      assertEquals(wanted, step)
      session.checked(now, RoomLookRefusal.IN_CALL)
      assertEnded(RoomLookEnd.Refused(RoomLookRefusal.IN_CALL))
    }
  }

  @Test fun someoneTalkingEndsItUntilTheFrameIsChosen() {
    listOf({ pass(2_000) }, { toTaking() }).forEach { reach ->
      again()
      reach()
      session.checked(now, RoomLookRefusal.JARVIS)
      assertEnded(RoomLookEnd.Refused(RoomLookRefusal.JARVIS))
    }
  }

  @Test fun aCheckThatHangsClosesTheCamera() {
    toTaking()
    now += RoomLookSession.STALE_MS + 1
    session.tick(now)
    assertEnded(RoomLookEnd.Refused(RoomLookRefusal.UNREADABLE))
  }

  @Test fun theFirstFramesOnlyPreview() {
    toTaking()
    val first = now + 50
    assertTrue(frames(bright))
    assertTrue("seen for a second first", now - first >= RoomLookSession.PREVIEW_MS)
    assertEquals(RoomLookStep.Keeping, step)
    assertFalse("only one frame is kept", session.frame(now + 50, bright))
  }

  @Test fun aFewSlowFramesAreNotSettledYet() {
    toTaking()
    repeat(WhosThereGlance.SETTLE_FRAMES) { now += 300; assertFalse(session.frame(now, bright)) }
    now += 300
    assertTrue(session.frame(now, bright))
  }

  @Test fun aCoveredOrDarkCameraClosesAfterFourSeconds() {
    toTaking()
    assertFalse(frames(dim, 1_500))
    pass(RoomLookSession.GOOD_FRAME_MS - 1_600)
    assertEquals(RoomLookStep.Taking, step)
    pass(200)
    assertEnded(RoomLookEnd.CoveredOrDark)
  }

  @Test fun noFrameAtAllIsNotCalledCovered() {
    toTaking()
    pass(RoomLookSession.GOOD_FRAME_MS)
    assertEnded(RoomLookEnd.NoPicture)
  }

  @Test fun aLightTurnedOnInTimeStillWorks() {
    toTaking()
    assertFalse(frames(dim, 1_500))
    assertTrue(frames(bright, 100))
  }

  @Test fun losingTheCameraEndsItUnlessTheFrameIsChosen() {
    toTaking()
    session.cameraFailed()
    assertEnded(RoomLookEnd.NoPicture)
  }

  @Test fun theCameraClosingAfterTheFrameIsNoFailure() {
    toTaking()
    assertTrue(frames(bright))
    session.cameraFailed()
    assertEquals(RoomLookStep.Keeping, step)
    assertTrue(session.taken(true, now))
    assertEquals(RoomLookStep.Picture, step)
  }

  @Test fun aPictureThatTakesTooLongEnds() {
    toTaking()
    assertTrue(frames(bright))
    pass(RoomLookSession.KEEP_MS)
    assertEnded(RoomLookEnd.NoPicture)
  }

  @Test fun aPictureThatCannotBeMadeEnds() {
    toTaking()
    assertTrue(frames(bright))
    assertFalse(session.taken(false, now))
    assertEnded(RoomLookEnd.NoPicture)
  }

  @Test fun aPictureThatArrivesAfterTheEndIsNotWanted() {
    toTaking()
    assertTrue(frames(bright))
    session.stop(RoomLookEnd.NotNow)
    assertFalse(session.taken(true, now))
    assertEnded(RoomLookEnd.NotNow)
  }

  @Test fun theWakeWordComingBackLeavesThePictureUp() {
    toTaking()
    assertTrue(frames(bright))
    session.checked(now, RoomLookRefusal.JARVIS)
    assertEquals(RoomLookStep.Keeping, step)
    assertTrue(session.taken(true, now))
    session.checked(now, RoomLookRefusal.JARVIS)
    assertEquals(RoomLookStep.Picture, step)
    session.checked(now, RoomLookRefusal.IN_CALL)
    assertEnded(RoomLookEnd.Refused(RoomLookRefusal.IN_CALL))
  }

  private fun toSending() {
    toTaking()
    assertTrue(frames(bright))
    assertTrue(session.sending(now))
    assertEquals(RoomLookStep.Sending, step)
  }

  @Test fun aPictureForHomeAssistantIsSentAndSaysWhen() {
    toSending()
    session.checked(now, RoomLookRefusal.JARVIS)
    assertEquals("the wake word is back", RoomLookStep.Sending, step)
    session.sent(RoomLookDelivery(RoomLookSent.SENT), "3:42 PM")
    assertEnded(RoomLookEnd.Sent("3:42 PM"))
  }

  @Test fun aFailedPostSaysNotSentOnlyWhenNoTryCanHaveArrived() {
    RoomLookSent.entries.filter { it != RoomLookSent.SENT }.forEach { last ->
      listOf(last.mayHaveArrived, true).forEach { maybe ->
        again()
        toSending()
        session.sent(RoomLookDelivery(last, maybe), "3:42 PM")
        assertEnded(if (maybe) RoomLookEnd.MaybeSent else RoomLookEnd.NotSent)
      }
    }
    assertEquals("The picture was not sent.", RoomLookCopy.end(RoomLookEnd.NotSent))
    assertFalse(RoomLookEnd.NotSent.leavesAtOnce)
  }

  @Test fun aPostWithoutAnAnswerEnds() {
    toSending()
    pass(RoomLookSession.SEND_MS)
    assertEnded(RoomLookEnd.MaybeSent)
  }

  /** "Not now", another screen, time up, turned off, a call: the post stops, but it may have arrived. */
  @Test fun whateverEndsAPostSaysItMayHaveArrived() {
    val stops = listOf(RoomLookEnd.NotNow, RoomLookEnd.Closed, RoomLookEnd.Refused(RoomLookRefusal.NOT_IN_FRONT))
    val checks = RoomLookRefusal.entries - RoomLookRefusal.JARVIS
    val ways: List<() -> Unit> = stops.map { end -> { session.stop(end) } } + checks.map { why -> { session.checked(now, why) } } +
        { session.tick(now + RoomLookSession.STALE_MS + 1) }
    ways.forEach { way ->
      again()
      toSending()
      way()
      session.sent(RoomLookDelivery(RoomLookSent.SENT), "3:42 PM")
      assertEnded(RoomLookEnd.MaybeSent)
    }
    assertFalse("it stays up to be read", RoomLookEnd.MaybeSent.leavesAtOnce)
    assertEquals(RoomLookCopy.MAYBE_SENT, RoomLookCopy.end(RoomLookEnd.MaybeSent))
  }

  @Test fun onlyAChosenPictureIsSent() {
    toTaking()
    assertFalse(session.sending(now))
    chooseAndShow()
    assertFalse("it is on the screen", session.sending(now))
  }

  private fun chooseAndShow() {
    assertTrue(frames(bright))
    assertTrue(session.taken(true, now))
  }

  @Test fun anUnattendedPictureGoesByItself() {
    toPicture()
    assertEquals(0, finished)
    pass(RoomLookSession.SHOW_MS)
    assertEnded(RoomLookEnd.Closed)
  }

  @Test fun theCameraIsAlwaysClosedBeforeMetaClosesIt() =
      assertTrue(RoomLookSession.GOOD_FRAME_MS + RoomLookSession.KEEP_MS < RoomLookSession.CAMERA_LIMIT_MS)

  @Test fun onlyAnEndWithNothingToSayLeavesAtOnce() {
    val refused = RoomLookRefusal.entries.map { RoomLookEnd.Refused(it) }
    assertEquals(setOf(RoomLookRefusal.NOT_IN_FRONT, RoomLookRefusal.SCREEN_NOT_AWAKE),
        refused.filter { it.leavesAtOnce }.map { it.why }.toSet())
    assertTrue(RoomLookEnd.NotNow.leavesAtOnce && RoomLookEnd.Closed.leavesAtOnce)
    assertFalse(RoomLookEnd.CoveredOrDark.leavesAtOnce || RoomLookEnd.NoPicture.leavesAtOnce)
  }
}
