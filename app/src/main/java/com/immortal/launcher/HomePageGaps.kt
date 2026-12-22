/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.HomeWidgetStore.HomeWidget

/**
 * Which empty pages the household meant to have, for one Customize session: those there when it began, and those that
 * came with a layout from a phone or a restore meanwhile. Only the others, emptied here, are closed at the end
 * ([HomeSlots.closeEmptyPages]).
 */
internal class HomePageGaps(start: List<HomeWidget>) {
  private var known = start
  var kept: Set<Int> = HomeSlots.emptyPages(start)
    private set

  /** An edit made here was saved as [after]. */
  fun edited(after: List<HomeWidget>) { known = after }

  /**
   * The layout is now [widgets]. If it isn't the last edit's, somebody else wrote it. One that only adds widgets (the
   * add flow does too) leaves our emptied pages ours; any other replaces the layout, and every gap in it is meant.
   */
  fun seen(widgets: List<HomeWidget>) {
    if (widgets == known) return
    val gaps = HomeSlots.emptyPages(widgets)
    kept = if (widgets.containsAll(known)) kept + (gaps - HomeSlots.emptyPages(known)) else gaps
    known = widgets
  }
}
