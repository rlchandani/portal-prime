/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * One due moment of one reminder. Moved to another time, on any Portal or the phone, it is another moment: this
 * one is over, and the new one is announced when it comes.
 */
internal data class ReminderMoment(val id: String, val dueMs: Long) {
  /** The reminder, or null when it was done, deleted or moved since. */
  fun reminderIn(s: ReminderState): Reminder? = s.reminders[id]?.takeIf { it.open && it.dueMs == dueMs }

  companion object {
    fun of(r: Reminder): ReminderMoment? = r.dueMs?.let { ReminderMoment(r.id, it) }
  }
}

/**
 * The due reminders of this Portal: the one on the banner, those waiting behind it, and the [ReminderDue.key]s already
 * announced here. Pure; [ReminderAlerts] keeps it and makes the sound.
 */
internal data class ReminderTurns(
    val shown: ReminderAlerts.Alert? = null,
    val waiting: List<ReminderMoment> = emptyList(),
    val announced: Set<String> = emptySet(),
) {
  /** After any change, and as time passes: what is over leaves, and what has come due joins once. */
  fun check(s: ReminderState, nowMs: Long): ReminderTurns {
    val due = ReminderDue.dueNow(s, nowMs, announced)
    val still = shown?.takeIf { it.moment.reminderIn(s) != null && nowMs - it.shownAtMs <= ReminderAlerts.SHOW_MS }
    val next = ReminderTurns(still,
        (waiting + due.mapNotNull { ReminderMoment.of(it) }).distinct().filter { it != still?.moment && it.reminderIn(s) != null },
        if (due.isEmpty()) announced else existing(s, announced + due.map(ReminderDue::key)))
    return if (still == null) next.advance(s, nowMs) else next
  }

  /** The next one waiting takes the banner, or nobody. */
  fun advance(s: ReminderState, nowMs: Long): ReminderTurns {
    val left = waiting.filter { it.reminderIn(s) != null }
    return copy(shown = left.firstOrNull()?.let { ReminderAlerts.Alert(it, nowMs, chimed = false) }, waiting = left.drop(1))
  }

  /** Only the keys of reminders that still exist, so the set stays small. */
  private fun existing(s: ReminderState, keys: Set<String>): Set<String> {
    val live = s.live.map(ReminderDue::key).toSet()
    return keys.filter { it in live }.toSet()
  }
}
