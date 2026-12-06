/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import kotlin.math.abs

/**
 * A single Portal's bid to answer one "Jarvis" utterance.
 *
 * @property deviceId stable household device id of the Portal that heard it.
 * @property wakeInstant a LOCAL clock reading in ms — for the owning device this is when it
 *   detected the wake; for a peer's claim it is the local time the claim ARRIVED (stamped on
 *   receipt). Keeping both on the receiver's own clock means wall-clock skew between Portals
 *   never enters the comparison (see [WakeArbiter]).
 * @property score the WakeScore smoothed probability (0..1); higher == louder == closer.
 * @property room human room label for logging only ("yielded to <room>"); never personal data.
 */
data class WakeClaim(
  val deviceId: String,
  val wakeInstant: Long,
  val score: Float,
  val room: String = "",
)

/** The arbiter's verdict for the local Portal. */
sealed interface WakeDecision {
  /** This Portal heard it clearest (or is alone): open Jarvis and answer. */
  data object Open : WakeDecision

  /** A louder peer won: suppress this wake. [toDevice]/[toRoom] are for logging only. */
  data class Yield(val toDevice: String, val toRoom: String) : WakeDecision
}

/**
 * Pure Echo-Spatial-Perception arbiter. Given this Portal's own claim and the peer claims it
 * collected during the arbitration window, decides whether to [WakeDecision.Open] Jarvis here
 * or [WakeDecision.Yield] to a clearer peer.
 *
 * Deterministic on every Portal: the full field (own + in-window peers) is ranked by score
 * descending, ties broken by the lexicographically smallest [WakeClaim.deviceId]. Because the
 * ranking is a total order over the shared claim set, each Portal independently names the SAME
 * winner — exactly one opens, the rest yield, no coordination round needed.
 */
object WakeArbiter {
  /**
   * How long to wait for peer claims before deciding, in ms. Long enough for a LAN round-trip
   * of a tiny signed datagram across Portals in earshot, short enough to stay below human-
   * perceptible wake latency. Only applied when peers are actually known (see the glue): a lone
   * Portal opens immediately and never pays this cost.
   */
  // 250 -> 150 ms (2026-12-05, "it takes time to react"): two Portals' engines fire within one 80 ms step of each other
  // and a signed datagram crosses the LAN in a few ms, so 150 still settles the same utterance; every wake was paying 250.
  const val DEFAULT_WINDOW_MS: Long = 150L

  fun decide(own: WakeClaim, peers: List<WakeClaim>, window: Long = DEFAULT_WINDOW_MS): WakeDecision {
    // Only peers whose wake belongs to the SAME utterance (within the window) contend.
    val sameUtterance = peers.filter { abs(it.wakeInstant - own.wakeInstant) <= window }
    val field = sameUtterance + own

    val winner = field.minWith(
      compareByDescending<WakeClaim> { it.score }.thenBy { it.deviceId },
    )

    return if (winner.deviceId == own.deviceId) {
      WakeDecision.Open
    } else {
      WakeDecision.Yield(toDevice = winner.deviceId, toRoom = winner.room)
    }
  }
}
