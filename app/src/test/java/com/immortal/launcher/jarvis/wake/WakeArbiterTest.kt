/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Echo Spatial Perception for Hearthpane: when several Portals hear "Jarvis" at once,
 * only the one that heard it clearest (loudest == closest) answers; the rest yield.
 *
 * The clarity signal is the WakeScore smoothed probability (0..1, higher == closer).
 * [WakeClaim.wakeInstant] is a LOCAL clock reading (own: detection time; peer: arrival
 * time stamped on receipt), so wall-clock skew between Portals never enters the compare —
 * see [WakeArbiter].
 */
class WakeArbiterTest {
  private val window = WakeArbiter.DEFAULT_WINDOW_MS

  private fun claim(id: String, score: Float, at: Long = 1_000L, room: String = "") =
    WakeClaim(deviceId = id, wakeInstant = at, score = score, room = room)

  @Test fun aPortalThatHearsItAloneAnswersImmediately() {
    val decision = WakeArbiter.decide(claim("me", 0.6f), peers = emptyList(), window = window)
    assertEquals(WakeDecision.Open, decision)
  }

  @Test fun theClearestPortalAnswersAndTheRestYield() {
    val me = claim("kitchen", 0.9f, room = "Kitchen")
    val faint = claim("hallway", 0.4f, room = "Hallway")
    assertEquals(WakeDecision.Open, WakeArbiter.decide(me, listOf(faint), window))

    // From the hallway's point of view, the kitchen is louder, so it yields.
    assertEquals(
      WakeDecision.Yield(toDevice = "kitchen", toRoom = "Kitchen"),
      WakeArbiter.decide(faint, listOf(me), window),
    )
  }

  @Test fun aTieIsBrokenDeterministicallyBySmallestDeviceId() {
    val a = claim("aaa", 0.7f, room = "Den")
    val b = claim("bbb", 0.7f, room = "Office")
    // "aaa" < "bbb": aaa opens, bbb yields to aaa — and both Portals agree.
    assertEquals(WakeDecision.Open, WakeArbiter.decide(a, listOf(b), window))
    assertEquals(
      WakeDecision.Yield(toDevice = "aaa", toRoom = "Den"),
      WakeArbiter.decide(b, listOf(a), window),
    )
  }

  @Test fun aClaimOutsideTheWindowIsADifferentWakeAndIsIgnored() {
    val me = claim("me", 0.3f, at = 1_000L)
    // Louder, but 1ms past the window: a separate utterance, not this one.
    val stale = claim("other", 0.99f, at = 1_000L + window + 1)
    assertEquals(WakeDecision.Open, WakeArbiter.decide(me, listOf(stale), window))
  }

  @Test fun aClaimRightAtTheWindowEdgeStillCounts() {
    val me = claim("me", 0.3f, at = 1_000L)
    val edge = claim("other", 0.99f, at = 1_000L + window)
    assertEquals(
      WakeDecision.Yield(toDevice = "other", toRoom = ""),
      WakeArbiter.decide(me, listOf(edge), window),
    )
  }

  @Test fun equalScoresInDifferentRoomsPickTheSameWinnerOnEveryPortal() {
    val living = claim("living", 0.55f, room = "Living Room")
    val bed = claim("bedroom", 0.55f, room = "Bedroom")
    val study = claim("study", 0.55f, room = "Study")
    // Every Portal, whatever its own vantage, must name the same winner ("bedroom").
    val winnerFromLiving = WakeArbiter.decide(living, listOf(bed, study), window)
    val winnerFromBed = WakeArbiter.decide(bed, listOf(living, study), window)
    val winnerFromStudy = WakeArbiter.decide(study, listOf(living, bed), window)
    assertEquals(WakeDecision.Yield("bedroom", "Bedroom"), winnerFromLiving)
    assertEquals(WakeDecision.Open, winnerFromBed)
    assertEquals(WakeDecision.Yield("bedroom", "Bedroom"), winnerFromStudy)
  }

  @Test fun theLoudestWinsEvenWhenItIsNotTheSmallestId() {
    val me = claim("aaa", 0.2f)
    val loud = claim("zzz", 0.95f, room = "Garage")
    assertEquals(WakeDecision.Yield("zzz", "Garage"), WakeArbiter.decide(me, listOf(loud), window))
  }

  @Test fun aDefaultWindowIsDefinedAndPositive() {
    assertTrue(WakeArbiter.DEFAULT_WINDOW_MS > 0)
  }
}
