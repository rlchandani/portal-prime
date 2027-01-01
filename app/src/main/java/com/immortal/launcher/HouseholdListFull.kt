/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What makes room on a list that took none of [names]; only what really does is said or offered. Pure. */
internal object HouseholdListFull {
  /** Removed things count for 30 days, and those of [names] that are new need a place beside them. */
  private fun mustWait(s: HouseholdListState, names: List<String>): Boolean =
      s.items.size + names.count { HouseholdListText.idFor(it) !in s.items } > HouseholdListOps.MAX_ENTRIES

  /** Whether all of [names] fit once what is ticked has been cleared. */
  fun clearDoneHelps(s: HouseholdListState, names: List<String>): Boolean =
      s.done().isNotEmpty() && !mustWait(s, names) && s.open().size + names.size <= HouseholdListOps.MAX_ITEMS

  /** [clearDone]: how the place that says it names that button. */
  fun help(s: HouseholdListState, names: List<String>, clearDone: String = "“Clear done”"): String = when {
    mustWait(s, names) -> "What was removed still takes up room for up to 30 days."
    clearDoneHelps(s, names) -> "$clearDone makes room."
    else -> "Remove something to make room."
  }

  fun text(s: HouseholdListState, names: List<String>, clearDone: String = "“Clear done”"): String =
      "The list is full. ${help(s, names, clearDone)}"

  /** What [refused] for several adds: with a button under it only the wait needs words. */
  fun note(s: HouseholdListState, names: List<String>): String = if (mustWait(s, names)) " ${help(s, names)}" else ""
}
