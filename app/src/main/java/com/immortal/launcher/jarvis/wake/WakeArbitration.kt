/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONObject

/**
 * The thin coordinator that turns one local "Hey Jarvis" into an Echo-Spatial-Perception round:
 * broadcast this Portal's claim, collect peers' claims for the same utterance, then let the pure
 * [WakeArbiter] decide whether to open Jarvis here or yield to a clearer Portal.
 *
 * All of its methods run on one thread (the launcher main thread in production; the bus hands peer
 * claims to it via `post`). Round state is immutable and simply reassigned, so there are no locks.
 *
 * Clock skew: peers' wall clocks are never trusted. Each incoming claim is stamped with THIS
 * device's own [now] reading on arrival, and the own claim with [now] at detection — so grouping
 * "same utterance within the window" compares only readings from one clock. LAN delivery of a
 * tiny datagram is a few ms, far inside the window.
 *
 * Single-Portal case is never slowed: if arbitration is off, or no peers are known, or no
 * household key exists to broadcast with, [onLocalWake] opens immediately with no wait.
 */
internal class WakeArbitration(
    private val enabled: () -> Boolean,
    private val peersKnown: () -> Boolean,
    private val selfId: () -> String,
    private val selfRoom: () -> String,
    private val now: () -> Long,
    private val broadcast: (JSONObject) -> Boolean,
    private val delay: Delay,
    private val onOpen: (heardAtMs: Long) -> Unit,
    private val onYield: (toRoom: String) -> Unit,
    private val onWaiting: () -> Unit = {},
    private val window: Long = WakeArbiter.DEFAULT_WINDOW_MS,
) {
  /** Schedules [block] after [delayMs]; returns a handle that cancels it if not yet run. */
  fun interface Delay {
    fun after(delayMs: Long, block: () -> Unit): () -> Unit
  }

  private data class Round(
      val own: WakeClaim,
      val peers: List<WakeClaim>,
      val heardAtMs: Long,
      val cancel: () -> Unit,
  ) {
    fun withPeer(peer: WakeClaim): Round = copy(peers = peers + peer)
  }

  private var round: Round? = null

  /** This Portal just heard the wake word (clarity [score], detected at [heardAtMs]). */
  fun onLocalWake(score: Float, heardAtMs: Long) {
    if (!enabled()) return onOpen(heardAtMs) // feature off: original single-Portal behaviour.

    val own = WakeClaim(deviceId = selfId(), wakeInstant = now(), score = score, room = selfRoom())
    // Tell the household either way, so a peer that does know us can weigh us in.
    broadcast(WakeClaimCodec.encode(score, own.room))

    if (!peersKnown()) return onOpen(heardAtMs) // alone: open now, no arbitration wait.

    round?.cancel?.invoke() // a fresh wake supersedes any round still open.
    round = Round(own = own, peers = emptyList(), heardAtMs = heardAtMs, cancel = delay.after(window, ::resolve))
    onWaiting() // gate reached: let the UI show instant "heard you" feedback while we wait.
  }

  /** A peer's signed claim arrived (deviceId [fromId], raw [body]); stamp it with local arrival. */
  fun onPeerClaim(fromId: String, body: JSONObject) {
    val current = round ?: return // no round in flight: a stray/late claim, ignore.
    val parsed = WakeClaimCodec.parse(body) ?: return
    round = current.withPeer(
        WakeClaim(deviceId = fromId, wakeInstant = now(), score = parsed.score, room = parsed.room))
  }

  private fun resolve() {
    val current = round ?: return
    round = null
    when (val decision = WakeArbiter.decide(current.own, current.peers, window)) {
      WakeDecision.Open -> onOpen(current.heardAtMs)
      is WakeDecision.Yield -> onYield(decision.toRoom)
    }
  }
}
