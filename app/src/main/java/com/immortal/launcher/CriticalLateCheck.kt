/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * A takeover's time can run out while the Portal sleeps, and then nobody notices until it wakes, perhaps hours later in a
 * dark bedroom. Its earlier, unanswered alerts are old news by then: they come back only when Home Assistant, asked again
 * over a new connection, says the sensor is still on. What the old connection last heard proves nothing. Immutable, pure.
 */
internal data class CriticalLateCheck(val waiting: List<CcAlert>, val askedMs: Long, val reconnecting: Boolean = false) {
  sealed interface Verdict {
    data class Wait(val check: CriticalLateCheck) : Verdict
    /** [confirmed], oldest first, say on screen that they were checked. */
    data class Show(val confirmed: List<CcAlert>) : Verdict
    data object Drop : Verdict
  }

  /** [skip]: answered in another room or dismissed meanwhile. */
  fun heard(s: CcUiState, nowMs: Long, skip: (CcAlert) -> Boolean): Verdict = when {
    nowMs - askedMs > ANSWER_MS -> Verdict.Drop
    s.connection.phase != CcPhase.LIVE -> Verdict.Wait(copy(reconnecting = true))
    !reconnecting -> Verdict.Wait(this) // still the old connection
    else -> waiting.filter { a -> !skip(a) && a.entityId !in s.unconfirmed && s.entities[a.entityId]?.state == "on" }
        .map { it.copy(body = "$STILL_ON ${it.body}") }.let { if (it.isEmpty()) Verdict.Drop else Verdict.Show(it) }
  }

  companion object {
    /** Later than this after its time, an expiry was slept through. */
    const val LATE_MS = 60_000L
    const val ANSWER_MS = 60_000L
    const val STILL_ON = "Checked just now: still active."

    fun late(deadlineMs: Long, nowMs: Long): Boolean = nowMs - deadlineMs > LATE_MS
  }
}
