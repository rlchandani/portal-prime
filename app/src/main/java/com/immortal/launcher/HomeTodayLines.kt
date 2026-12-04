/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

/** The Today widget's to-do row, read from the shared household list (the retired TodoStore no longer changes). */
internal object HomeTodayLines {
  fun openToDos(list: HouseholdListState): Int = list.open().size

  /** "1 to-do" / "3 to-dos"; null hides the row. */
  fun toDoRow(open: Int): String? = when {
    open <= 0 -> null
    open == 1 -> "1 to-do"
    else -> "$open to-dos"
  }
}
