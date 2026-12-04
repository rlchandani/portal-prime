/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Which ISS pass the Tools panel leads with (owner-approved 2026-12-04): the highest visible pass
 * in the next day, because a high pass is the easiest to spot; otherwise the next pass of any kind.
 * Pure and unit-tested.
 */
internal object IssBestPass {
    const val WINDOW_MS = 24L * 3_600_000L

    /** The visible pass to look up for; null when nothing visible is coming within [WINDOW_MS]. */
    fun best(upcoming: List<IssPasses.Pass>, nowMs: Long): IssPasses.Pass? =
        upcoming.filter { it.visible && it.startMillis < nowMs + WINDOW_MS }
            .maxWithOrNull(compareBy<IssPasses.Pass> { it.maxElevationDeg }.thenByDescending { it.startMillis })

    /** The lead card: the best visible pass, else the next pass so the card is never empty. */
    fun lead(upcoming: List<IssPasses.Pass>, nowMs: Long): IssPasses.Pass? =
        best(upcoming, nowMs) ?: upcoming.firstOrNull()

    /** Whole minutes above the horizon, at least one. */
    fun minutesOverhead(pass: IssPasses.Pass): Int =
        ((pass.endMillis - pass.startMillis) / 60_000L).toInt().coerceAtLeast(1)
}
