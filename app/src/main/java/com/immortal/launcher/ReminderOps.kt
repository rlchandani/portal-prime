/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Pure edits of a [ReminderState]. Every change bumps the reminder's seq past this replica's copy
 * and [baseSeq] (the newest copy the caller saw), so it wins the household merge. Drafts are
 * validated here, whoever sends them (Portal sheet, phone, Jarvis).
 */
internal object ReminderOps {
  const val MOVED = "reminder_moved"
  /** Saving would show others a private title the person at the sheet hasn't seen. */
  const val MADE_PRIVATE = "reminder_made_private"
  /** It was to be made private for its owner, but it has another owner by now and is still public. */
  const val REASSIGNED = "reminder_reassigned"

  fun add(s: ReminderState, id: String, draft: ReminderDraft, createdBy: String, by: String, nowMs: Long): ReminderResult {
    if (s.reminders.containsKey(id)) return ReminderResult.Refused("duplicate_reminder")
    if (s.live.size >= ReminderLimits.MAX_LIVE) return ReminderResult.Refused("too_many_reminders")
    val clean = validate(draft, nowMs) ?: return ReminderResult.Refused("invalid_reminder")
    val creator = ChoreText.clean(createdBy, ReminderLimits.CREATOR_MAX).orEmpty()
    val r = Reminder(id, clean.title, clean.person, clean.personName, clean.dueMs, done = false, private = clean.private,
        createdBy = creator, createdMs = nowMs, seq = 1L, by = by)
    return ReminderResult.Ok(s.copy(reminders = s.reminders + (id to r)), r)
  }

  /** Rewrites what it says (title, owner, due, private); done and history stay. */
  fun edit(s: ReminderState, id: String, draft: ReminderDraft, by: String, nowMs: Long, baseSeq: Long = 0L): ReminderResult {
    val old = s.reminders[id]?.takeUnless { it.deleted } ?: return ReminderResult.Refused("unknown_reminder")
    val clean = validate(draft, nowMs, old.dueMs) ?: return ReminderResult.Refused("invalid_reminder")
    val next = old.copy(title = clean.title, person = clean.person, personName = clean.personName, dueMs = clean.dueMs,
        private = clean.private, seq = nextSeq(old.seq, baseSeq, if (clean.private && !old.private) PRIVATE_STEP else 1L), by = by)
    return ReminderResult.Ok(s.copy(reminders = s.reminders + (id to next)), next)
  }

  /**
   * Saves only what [draft] changes about [opened], the reminder as a sheet or a phone opened with it. Whatever was changed
   * elsewhere meanwhile (put off, made private) stays, unless the sheet changed that very thing.
   */
  fun editChanged(s: ReminderState, opened: Reminder, draft: ReminderDraft, by: String, nowMs: Long,
                  baseSeq: Long = 0L): ReminderResult {
    val now = s.reminders[opened.id]?.takeUnless { it.deleted } ?: return ReminderResult.Refused("unknown_reminder")
    val sameTitle = ChoreText.clean(draft.title, ReminderLimits.TITLE_MAX) == opened.title
    val due = if (draft.dueMs == opened.dueMs) now.dueMs else draft.dueMs
    // Never answered as saved while it stays public.
    if (draft.person == opened.person && now.person != draft.person && draft.private && !opened.private && !now.private)
      return ReminderResult.Refused(REASSIGNED)
    val merged = if (draft.person != opened.person) draft.copy(dueMs = due) else ReminderDraft(
        title = draft.title, person = now.person,
        personName = now.personName.ifBlank { if (now.person == draft.person) draft.personName else "" }, dueMs = due,
        // The switch was about this owner; it says nothing about another one.
        private = if (draft.private == opened.private || now.person != draft.person) now.private else draft.private)
    // Made private, or renamed while private, since it was opened: giving it to someone else, or showing it, was decided
    // about another text. A title typed here is known, but one that was made private meanwhile stays with its owner.
    val shows = merged.person != now.person || !merged.private
    val unseen = !opened.private || (sameTitle && now.title != opened.title)
    if (now.private && shows && unseen) return ReminderResult.Refused(MADE_PRIVATE)
    return edit(s, opened.id, if (sameTitle) merged.copy(title = now.title) else merged, by, nowMs, baseSeq)
  }

  /**
   * Moves the open reminder that was due at [fromDueMs] to [delayMs] from now; nothing else about it changes. Refused
   * with [MOVED] when it was done or moved meanwhile: a tap on an old banner, or a second tap, must not move it again.
   */
  fun later(s: ReminderState, id: String, fromDueMs: Long, delayMs: Long, by: String, nowMs: Long): ReminderResult {
    val old = s.reminders[id]?.takeUnless { it.deleted } ?: return ReminderResult.Refused("unknown_reminder")
    if (old.done || old.dueMs != fromDueMs) return ReminderResult.Refused(MOVED)
    val due = nowMs + delayMs
    if (!ReminderCodec.isTime(due)) return ReminderResult.Refused("invalid_reminder")
    val next = old.copy(dueMs = due, seq = nextSeq(old.seq, 0L), by = by)
    return ReminderResult.Ok(s.copy(reminders = s.reminders + (id to next)), next)
  }

  /*
   * How many versions a change goes on. Two Portals can change one reminder before they have exchanged, and the higher
   * version then wins whole, by the merge rule older Portals have too. [later], another edit and the undo of Done go
   * one. The others win over those: Done; further, a deletion; and furthest, making it private, as the other copy is
   * still public. The gaps are wide because several changes may follow each other on one side: Done, its undo, a
   * deletion and bringing that back ([BroughtBack]) together never reach the version of a copy made private. Showing
   * it to everybody again is an edit of the private copy, so it starts from there and needs no step of its own.
   * Not for a change made on a Portal with an older version, which always goes one: that ends with its update.
   *
   * Known, and left so:
   * - One Portal makes it private; meanwhile another does too and then shows it to everybody again on purpose. That one is
   *   one version further: it wins, and the first choice is lost.
   * - One Portal deletes it and brings it back while another is offline. If that one deleted it too, it comes back. If it
   *   tapped Done first and then deleted, the restored one disappears again. If it only tapped Done, it is open again.
   */
  private const val DONE_STEP = 2L
  private const val DELETE_STEP = 1_000L
  private const val PRIVATE_STEP = 1_000_000L

  fun setDone(s: ReminderState, id: String, done: Boolean, by: String, nowMs: Long, baseSeq: Long = 0L): ReminderResult {
    val old = s.reminders[id]?.takeUnless { it.deleted } ?: return ReminderResult.Refused("unknown_reminder")
    if (old.done == done) return ReminderResult.Ok(s, old)
    val next = old.copy(done = done, doneMs = if (done) nowMs else 0L,
        seq = nextSeq(old.seq, baseSeq, if (done) DONE_STEP else 1L), by = by)
    return ReminderResult.Ok(s.copy(reminders = s.reminders + (id to next)), next)
  }

  /** Tombstones it; [Reminder.doneMs] then records when, so the tombstone outlives stale copies. */
  fun delete(s: ReminderState, id: String, by: String, nowMs: Long, baseSeq: Long = 0L): ReminderResult {
    val old = s.reminders[id]?.takeUnless { it.deleted } ?: return ReminderResult.Refused("unknown_reminder")
    val next = old.copy(deleted = true, doneMs = nowMs, seq = nextSeq(old.seq, baseSeq, DELETE_STEP), by = by)
    return ReminderResult.Ok(s.copy(reminders = s.reminders + (id to next)), next)
  }

  /**
   * Done reminders older than [ReminderLimits.DONE_KEEP_MS] become tombstones (so every replica
   * forgets them the same way); old tombstones are dropped, newest [ReminderLimits.MAX_TOMBSTONES] kept.
   */
  fun prune(s: ReminderState, nowMs: Long): ReminderState {
    val aged = s.reminders.mapValues { (_, r) ->
      if (!r.deleted && r.done && r.doneMs > 0 && nowMs - r.doneMs > ReminderLimits.DONE_KEEP_MS)
        r.copy(deleted = true, seq = r.seq + 1) else r
    }
    val (dead, live) = aged.values.partition { it.deleted }
    val keptDead = dead.filter { nowMs - maxOf(it.doneMs, it.createdMs) <= ReminderLimits.TOMBSTONE_KEEP_MS }
        .sortedWith(compareByDescending<Reminder> { it.seq }.thenBy { it.id }).take(ReminderLimits.MAX_TOMBSTONES)
    val next = ReminderState((live + keptDead).associateBy { it.id })
    return if (next == s) s else next
  }

  /** A cleaned draft, or null: empty title, bad person, private household, or junk due time. */
  fun validate(d: ReminderDraft, nowMs: Long, previousDue: Long? = null): ReminderDraft? {
    val title = ChoreText.clean(d.title, ReminderLimits.TITLE_MAX) ?: return null
    if (d.person != null && !ReminderCodec.isPersonId(d.person)) return null
    val name = if (d.person == null) "" else ChoreText.clean(d.personName, ReminderLimits.NAME_MAX) ?: return null
    val due = d.dueMs
    if (due != null && due != previousDue && (!ReminderCodec.isTime(due) || due - nowMs > ReminderLimits.MAX_DUE_AHEAD_MS)) return null
    return ReminderDraft(title, d.person, name, due, d.private && d.person != null)
  }

  private fun nextSeq(local: Long, base: Long, step: Long = 1L): Long = maxOf(local, base) + step
}
