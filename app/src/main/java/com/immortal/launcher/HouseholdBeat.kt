/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import kotlin.random.Random

/**
 * Says every quarter of an hour what this Portal has ([parts], one small signal each). A signal can get lost whole, and
 * then two Portals stayed different until somebody changed something. A Portal that has the same doesn't answer.
 *
 * Everything runs on the one thread behind [later]. [now] goes on while the device sleeps, [later] may not: so
 * [screenOn] makes up for a beat that was missed.
 */
internal class HouseholdBeat(
    /** Whether there is a household to tell. */
    private val ready: () -> Boolean,
    private val parts: List<() -> Unit>,
    private val later: (Long, () -> Unit) -> Unit,
    private val now: () -> Long,
    /** Keeps Portals that started together, as after a power cut, from asking all at once. */
    private val shift: () -> Long = { Random.nextLong(MAX_SHIFT_MS + 1) },
) {
  private var turn = 0
  private var dueAt = 0L

  fun start() = later(0L) { arm() }

  fun screenOn() = later(0L) { if (turn > 0 && now() >= dueAt) beat() }

  /** The one before, if it still waits, does nothing any more. */
  private fun arm() {
    val delayMs = INTERVAL_MS + shift().coerceIn(0L, MAX_SHIFT_MS)
    val mine = ++turn
    dueAt = now() + delayMs
    later(delayMs) { if (mine == turn) beat() }
  }

  private fun beat() {
    arm()
    if (!ready()) return
    parts.forEach { part ->
      runCatching(part).onFailure { Log.w("ImmortalHouseholdBus", "a household signal failed: ${it.javaClass.simpleName}") }
    }
  }

  companion object {
    const val INTERVAL_MS = 15 * 60_000L
    const val MAX_SHIFT_MS = 2 * 60_000L
  }
}
