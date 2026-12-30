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
 * was when it was deleted and not as in the backup: a later text, tick, owner or "private" stays. Everything else is as the
 * backup has it, with its old version. Pure; a deletion this Portal doesn't know of isn't undone.
 */
internal object BroughtBack {
  /** [state] to restore; [count] entries in it were deleted here. */
  data class Result<S>(val state: S, val count: Int)

  fun chores(saved: ChoreState, here: ChoreState, by: String): Result<ChoreState> {
    val kids = back(saved.kids, here.kids, { it.deleted }, { it.seq }) { it.copy(deleted = false, seq = it.seq + 1, by = by) }
    val allKids = saved.kids + kids
    val chores = back(saved.chores, here.chores, { it.deleted }, { it.seq }) { it.copy(deleted = false, seq = it.seq + 1, by = by) }
        .filterValues { it.kid == null || allKids[it.kid]?.deleted == false }
    return Result(saved.copy(kids = allKids, chores = saved.chores + chores), kids.size + chores.size)
  }

  fun reminders(saved: ReminderState, here: ReminderState, by: String, nowMs: Long): Result<ReminderState> {
    val back = back(saved.reminders, here.reminders, { it.deleted }, { it.seq }) {
      it.copy(deleted = false, seq = it.seq + 1, by = by, doneMs = if (it.done) it.doneMs else 0L)
      // Nobody deleted one that was done long ago: it was cleared away, and would be again.
    }.filterValues { !it.done || nowMs - it.doneMs <= ReminderLimits.DONE_KEEP_MS }
    return Result(ReminderState(saved.reminders + back), back.size)
  }

  fun list(saved: HouseholdListState, here: HouseholdListState, by: String, at: Long): Result<HouseholdListState> {
    val back = saved.items.filter { (id, item) -> item.alive && here.items[id]?.alive == false }.mapValues { (id, item) ->
      val restored = HouseholdListOps.restore(here, id, by, at, local = true).state.items.getValue(id)
      HouseholdListMerge.mergeItem(item, restored)
    }
    return Result(HouseholdListState(saved.items + back), back.size)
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
