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
  /** The same text as [ReminderDue.key]. */
  val key: String get() = "$id@$dueMs"

  /** The reminder, or null when it was done, deleted or moved since. */
  fun reminderIn(s: ReminderState): Reminder? = s.reminders[id]?.takeIf { it.open && it.dueMs == dueMs }

  companion object {
    fun of(r: Reminder): ReminderMoment? = r.dueMs?.let { ReminderMoment(r.id, it) }

    /**
     * The [key]s of those a restore brought back ([BroughtBack], also on another Portal) after they were due. Nothing else
     * makes a deleted reminder live again, and an old one must not ring for it.
     */
    fun backTooLate(before: ReminderState, after: ReminderState, nowMs: Long): Set<String> =
        after.reminders.values.filter { it.open && before.reminders[it.id]?.deleted == true }
            .mapNotNull(::of).filter { it.dueMs <= nowMs }.map { it.key }.toSet()
  }
}

/**
 * The due reminders of this Portal: the one on the banner, those waiting behind it, and the [ReminderDue.key]s of
 * those that have been on the banner. A waiting one isn't among these, so after a restart it is still due.
 * Pure; [ReminderAlerts] keeps it and makes the sound.
 */
internal data class ReminderTurns(
    val shown: ReminderAlerts.Alert? = null,
    val waiting: List<ReminderMoment> = emptyList(),
    val announced: Set<String> = emptySet(),
) {
  /**
   * After any change, and as time passes: what is over leaves, and what has come due joins once. What was due by
   * [restoredMs] never joins; a time still to come is from a clock that was wrong and counts for nothing.
   */
  fun check(s: ReminderState, nowMs: Long, restoredMs: Long = 0L): ReminderTurns {
    // Every time: a moment moved away is forgotten at once, so moved back it is announced like any other.
    val known = existing(s, nowMs)
    val due = ReminderDue.dueNow(s, nowMs, known).filter { restoredMs > nowMs || (it.dueMs ?: 0L) > restoredMs }
    val still = shown?.takeIf { it.moment.reminderIn(s) != null && nowMs - it.shownAtMs <= ReminderAlerts.SHOW_MS }
    val next = ReminderTurns(still,
        (waiting + due.mapNotNull { ReminderMoment.of(it) }).distinct().filter { it != still?.moment && it.reminderIn(s) != null },
        known)
    return if (still == null) next.advance(s, nowMs) else next
  }

  /** The next one waiting takes the banner, or nobody. */
  fun advance(s: ReminderState, nowMs: Long): ReminderTurns {
    val left = waiting.filter { it.reminderIn(s) != null }
    val first = left.firstOrNull() ?: return copy(shown = null, waiting = emptyList())
    return ReminderTurns(ReminderAlerts.Alert(first, nowMs, chimed = false), left.drop(1), announced + first.key)
  }

  /** [m] was answered here. Changes nothing when it has already made way for the next one, which nobody has read yet. */
  fun answered(m: ReminderMoment, s: ReminderState, nowMs: Long): ReminderTurns = if (shown?.moment == m) advance(s, nowMs) else this

  /**
   * The announced moments that still are one, so the set stays small. One of a reminder unknown here stays as long as it
   * could be announced: after an unreadable file the replica is empty until the other Portals send it again.
   */
  private fun existing(s: ReminderState, nowMs: Long): Set<String> = announced.filter { key ->
    val r = s.reminders[key.substringBeforeLast('@')]
    if (r != null) !r.deleted && ReminderDue.key(r) == key
    else key.substringAfterLast('@').toLongOrNull()?.let { nowMs - it <= ReminderDue.LATE_LIMIT_MS } == true
  }.toSet()
}
