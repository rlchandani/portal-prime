/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * How many entries of a backup may not stay as restored: this Portal held them newer, or deleted, so other Portals may
 * too, and theirs win at the next exchange. One added since the backup counts as well, as they may send it again; one
 * added and deleted since doesn't, as nobody would notice. Nor do ticks: every day has new ones. Pure.
 * What only the others know can't be counted here.
 */
internal object RestoredEntries {
  fun chores(before: ChoreState, saved: ChoreState): Int {
    val merged = ChoreMerge.merge(before, saved)
    return changed(merged.kids, saved.kids) { it.deleted } + changed(merged.chores, saved.chores) { it.deleted }
  }

  /** Against [saved] as it is kept at [nowMs]: one done long ago leaves by its age, here as in the backup. */
  fun reminders(before: ReminderState, saved: ReminderState, nowMs: Long): Int {
    val kept = ReminderOps.prune(saved, nowMs)
    return changed(ReminderMerge.merge(before, kept).reminders, kept.reminders) { it.deleted }
  }

  fun list(before: HouseholdListState, saved: HouseholdListState): Int =
      changed(HouseholdListMerge.merge(before, saved).items, saved.items) { !it.alive }

  private fun <T> changed(merged: Map<String, T>, saved: Map<String, T>, gone: (T) -> Boolean): Int =
      merged.count { (id, entry) -> entry != saved[id] && (id in saved || !gone(entry)) }
}
