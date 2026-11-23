/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The threading/IO glue around [WakeArbiter]: broadcast-then-wait vs. open-immediately, peer-claim
 * collection, and quiet yielding. A manual [FakeDelay] stands in for the main-thread Handler so the
 * window elapses deterministically with no real time.
 */
class WakeArbitrationTest {
  /** Captures a scheduled block so a test can fire it (window elapsed) or assert it never ran. */
  private class FakeDelay : WakeArbitration.Delay {
    var pending: (() -> Unit)? = null
    var cancelled = false
    override fun after(delayMs: Long, block: () -> Unit): () -> Unit {
      pending = block
      return { cancelled = true; pending = null }
    }
    fun fire() = pending?.invoke()
  }

  private var opened = 0
  private var yieldedTo: String? = null
  private var broadcasts = 0
  private var waiting = 0
  private val sent = mutableListOf<JSONObject>()

  private fun arbiter(
    enabled: Boolean = true,
    peers: Boolean = true,
    self: String = "me",
    room: String = "Kitchen",
    canSend: Boolean = true,
    delay: WakeArbitration.Delay,
    clock: () -> Long = { 1_000L },
  ) = WakeArbitration(
    enabled = { enabled },
    peersKnown = { peers },
    selfId = { self },
    selfRoom = { room },
    now = clock,
    broadcast = { body -> sent.add(body); broadcasts++; canSend },
    delay = delay,
    onOpen = { opened++ },
    onYield = { yieldedTo = it },
    onWaiting = { waiting++ },
  )

  @Test fun aLonePortalOpensImmediatelyWithoutWaiting() {
    val delay = FakeDelay()
    arbiter(peers = false, delay = delay).onLocalWake(score = 0.6f, heardAtMs = 10L)
    assertEquals("opened right away", 1, opened)
    assertNull("no window was scheduled", delay.pending)
    assertEquals("no 'heard you' wait state when alone", 0, waiting)
  }

  @Test fun withTheFeatureOffItBehavesLikeTheOldDirectHandoff() {
    val delay = FakeDelay()
    arbiter(enabled = false, delay = delay).onLocalWake(0.6f, 10L)
    assertEquals(1, opened)
    assertEquals("nothing broadcast when off", 0, broadcasts)
    assertNull(delay.pending)
  }

  @Test fun withPeersItBroadcastsAndWaitsRatherThanOpeningAtOnce() {
    val delay = FakeDelay()
    arbiter(delay = delay).onLocalWake(0.6f, 10L)
    assertEquals("claimed to the household", 1, broadcasts)
    assertEquals("did not open yet", 0, opened)
    assertTrue("a window is pending", delay.pending != null)
    assertEquals("UI told to show instant feedback while waiting", 1, waiting)
  }

  @Test fun clearestLocalPortalOpensWhenTheWindowElapses() {
    val delay = FakeDelay()
    val a = arbiter(self = "me", delay = delay)
    a.onLocalWake(score = 0.9f, heardAtMs = 10L)
    a.onPeerClaim("hallway", WakeClaimCodec.encode(0.4f, "Hallway"))
    delay.fire()
    assertEquals(1, opened)
    assertNull(yieldedTo)
  }

  @Test fun aFainterPortalYieldsQuietlyToTheLouderPeer() {
    val delay = FakeDelay()
    val a = arbiter(self = "me", delay = delay)
    a.onLocalWake(score = 0.3f, heardAtMs = 10L)
    a.onPeerClaim("kitchen", WakeClaimCodec.encode(0.9f, "Kitchen"))
    delay.fire()
    assertEquals("did not open", 0, opened)
    assertEquals("yielded with the winner's room for the log", "Kitchen", yieldedTo)
  }

  @Test fun peerClaimsArrivingWithNoRoundInFlightAreIgnored() {
    val delay = FakeDelay()
    val a = arbiter(peers = false, delay = delay)
    // Lone portal already opened; a late stray claim must not crash or reopen.
    a.onLocalWake(0.6f, 10L)
    a.onPeerClaim("ghost", WakeClaimCodec.encode(0.99f, "Nowhere"))
    assertEquals(1, opened)
  }

  @Test fun aMalformedPeerClaimIsDroppedAndDoesNotDisturbTheRound() {
    val delay = FakeDelay()
    val a = arbiter(self = "me", delay = delay)
    a.onLocalWake(score = 0.5f, heardAtMs = 10L)
    a.onPeerClaim("junk", JSONObject().put("r", "no score here"))
    delay.fire()
    assertEquals("still the only valid claim, so it opens", 1, opened)
  }

  @Test fun aSecondWakeSupersedesTheRoundStillOpen() {
    val first = FakeDelay()
    val a = arbiter(self = "me", delay = first)
    a.onLocalWake(0.5f, 10L)
    a.onLocalWake(0.6f, 20L)
    assertTrue("the first window was cancelled", first.cancelled)
  }
}
