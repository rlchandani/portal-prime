/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * A backup restored so that what was deleted here since comes back for good. What is live in the backup and only a deletion
 * here gets the next version, written by this Portal, so it wins over that deletion on every Portal. It comes back as it
 * was when it was deleted and not as in the backup: a later text, tick, owner or "private" stays. What this Portal itself
 * wrote since stays too: that may be from a restore like this one, and with its old version it would be deleted again.
 * Everything else is as the backup has it, with its old version. Pure; a deletion this Portal doesn't know of isn't undone.
 */
internal object BroughtBack {
  /**
   * [state] to restore; [count] entries in it were deleted here. [left] chores were too, but moved before to a child the
   * backup doesn't have: they are as in the backup, and may be deleted again.
   */
  data class Result<S>(val state: S, val count: Int, val left: Int = 0)

  fun chores(saved: ChoreState, here: ChoreState, by: String): Result<ChoreState> {
    val kids = back(saved.kids, here.kids, { it.deleted }, { it.seq }) { it.copy(deleted = false, seq = it.seq + 1, by = by) }
    val allKids = saved.kids + kept(saved.kids, here.kids, by, { it.deleted }, { it.seq }, { it.by }) + kids
    val gone = back(saved.chores, here.chores, { it.deleted }, { it.seq }) { it.copy(deleted = false, seq = it.seq + 1, by = by) }
    val chores = gone.filterValues { it.kid == null || allKids[it.kid]?.deleted == false }
    val own = kept(saved.chores, here.chores, by, { it.deleted }, { it.seq }, { it.by })
        .filterValues { it.kid == null || allKids[it.kid]?.deleted == false }
    return Result(saved.copy(kids = allKids, chores = saved.chores + own + chores), kids.size + chores.size,
        left = gone.size - chores.size)
  }

  fun reminders(saved: ReminderState, here: ReminderState, by: String, nowMs: Long): Result<ReminderState> {
    val back = back(saved.reminders, here.reminders, { it.deleted }, { it.seq }) {
      it.copy(deleted = false, seq = it.seq + 1, by = by, doneMs = if (it.done) it.doneMs else 0L)
      // Nobody deleted one that was done long ago: it was cleared away, and would be again.
    }.filterValues { !it.done || nowMs - it.doneMs <= ReminderLimits.DONE_KEEP_MS }.mapValues { (id, r) ->
      // Whoever deleted it may not have known that it was private by then.
      val old = saved.reminders.getValue(id)
      if (old.private && !r.private) r.copy(private = true, person = old.person, personName = old.personName) else r
    }
    val own = kept(saved.reminders, here.reminders, by, { it.deleted }, { it.seq }, { it.by })
    return Result(ReminderState(saved.reminders + own + back), back.size)
  }

  /**
   * [restored] without showing anybody what is private [here]: that stays as it is here, for its owner, and not as in the
   * backup, unless that has a newer private copy. An older private one is no better than a public one: since then it may
   * have been public, or another person's. Its version never goes back either, or the next "Done" on a copy still public elsewhere would win and show it
   * to everybody again; it goes one on, written by this Portal ([by]; null: not known). One that is deleted here and live
   * in [restored] is live again, but yields to that deletion where another Portal has it.
   */
  fun stillPrivate(restored: ReminderState, here: ReminderState, by: String?): ReminderState =
      ReminderState(restored.reminders.mapValues { (id, r) ->
        val held = here.reminders[id]
        when {
          held == null || !held.private || r == held || (r.private && r.seq > held.seq) -> r
          held.deleted && !r.deleted -> held.copy(deleted = false, done = r.done, doneMs = r.doneMs)
          else -> held.copy(seq = held.seq + 1, by = by ?: held.by)
        }
      })

  fun list(saved: HouseholdListState, here: HouseholdListState, by: String, at: Long): Result<HouseholdListState> {
    val back = saved.items.filter { (id, item) -> item.alive && here.items[id]?.alive == false }.mapValues { (id, item) ->
      val restored = HouseholdListOps.restore(here, id, by, at, local = true).state.items.getValue(id)
      HouseholdListMerge.mergeItem(item, restored)
    }
    val own = saved.items.filter { (id, item) -> item.alive && here.items[id]?.let { broughtBackBefore(item, it, by) } == true }
        .mapValues { (id, item) -> HouseholdListMerge.mergeItem(item, here.items.getValue(id)) }
    return Result(HouseholdListState(saved.items + own + back), back.size)
  }

  private fun broughtBackBefore(saved: HouseholdItem, held: HouseholdItem, by: String): Boolean {
    val removal = held.removal ?: return false
    return !removal.removed && removal.stamp.by == by && (saved.removal == null || removal.stamp > saved.removal.stamp)
  }

  /** The entries live in [saved] and here, but newer here and written by this Portal ([by]). */
  private fun <T : Any> kept(
      saved: Map<String, T>, here: Map<String, T>, by: String, deleted: (T) -> Boolean, seq: (T) -> Long, writer: (T) -> String,
  ): Map<String, T> = buildMap {
    for ((id, entry) in saved) {
      val held = here[id] ?: continue
      if (!deleted(entry) && !deleted(held) && seq(held) > seq(entry) && writer(held) == by) put(id, held)
    }
  }

  /** The entries live in [saved] and deleted in [here], as [bring] makes them. One the backup has newer needs nothing. */
  private fun <T : Any> back(
      saved: Map<String, T>, here: Map<String, T>, deleted: (T) -> Boolean, seq: (T) -> Long, bring: (T) -> T,
  ): Map<String, T> = buildMap {
    for ((id, entry) in saved) {
      val held = here[id] ?: continue
      if (!deleted(entry) && deleted(held) && seq(held) >= seq(entry)) put(id, bring(held))
    }
  }
}
