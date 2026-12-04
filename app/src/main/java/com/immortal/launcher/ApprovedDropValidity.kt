/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** The slot a dragged widget would land in: its key, slot column (0–3) and slot row (0–1). */
internal data class ApprovedDropTarget(val key: String, val column: Int, val row: Int)

/**
 * Remembers whether the last drop target fits, so a drag asks the layout (HomeSlots.moveForEditing)
 * only when the target cell changes rather than on every frame of the drag.
 */
internal class ApprovedDropValidity {
  private var last: ApprovedDropTarget? = null
  private var lastFits = false

  fun fits(target: ApprovedDropTarget, check: (key: String, column: Int, row: Int) -> Boolean): Boolean {
    if (target != last) {
      lastFits = check(target.key, target.column, target.row)
      last = target
    }
    return lastFits
  }

  fun reset() {
    last = null
  }
}
