/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlin.math.floor

/**
 * Which rows of the long list are built. The list keeps its full height and every row its fixed place; items run
 * down the columns, so one range of rows holds for each column. Pure; pixels in, rows and item indexes out.
 */
internal object HouseholdListWindow {
  /** Rows built above and below the one a TV remote is on, so there is always a next one to move to. */
  const val FOCUS_ROWS = 3

  fun rowCount(size: Int, cols: Int): Int = (size + cols - 1) / cols

  /**
   * The rows within one screen of the visible part. [top] is where the grid starts in the scrolled content; [screen]
   * is the whole screen's height, never less than the visible part.
   */
  fun near(scroll: Int, top: Int, screen: Int, rowPx: Float, rows: Int): IntRange {
    val first = floor((scroll - top - screen) / rowPx).toInt().coerceAtLeast(0)
    val last = floor((scroll - top + 2f * screen) / rowPx).toInt().coerceAtMost(rows - 1)
    return if (first > last) IntRange.EMPTY else first..last
  }

  /**
   * [scroll], no further than the end of all [rowsInAll] rows. After many rows went at once the old place lies far
   * below the shorter list until it is measured; without this that frame would show no rows.
   */
  fun within(scroll: Int, rowsInAll: Int, rowPx: Float): Int = minOf(scroll, (rowsInAll * rowPx).toInt())

  /** The rows around the item at [index] (-1: none). */
  fun around(index: Int, rows: Int): IntRange {
    if (index < 0) return IntRange.EMPTY
    val row = index % rows
    return (row - FOCUS_ROWS).coerceAtLeast(0)..(row + FOCUS_ROWS).coerceAtMost(rows - 1)
  }

  /** Item indexes to build, in list order: [near] and [focus] in every column, and always the [dragged] one (-1: none). */
  fun build(size: Int, cols: Int, near: IntRange, focus: IntRange, dragged: Int): List<Int> {
    val rows = rowCount(size, cols)
    val out = ArrayList<Int>()
    for (index in 0 until size) {
      val row = index % rows
      if (row in near || row in focus || index == dragged) out += index
    }
    return out
  }

  /** Where the item at [index] lands when it is let go [dx], [dy] away from its place, over a built row or not. */
  fun dropIndex(index: Int, dx: Float, dy: Float, pitchX: Float, rowPx: Float, size: Int, cols: Int): Int {
    val rows = rowCount(size, cols)
    val x = (index / rows) * pitchX + pitchX / 2 + dx
    val y = (index % rows) * rowPx + rowPx / 2 + dy
    return ((x / pitchX).toInt().coerceIn(0, cols - 1) * rows + (y / rowPx).toInt().coerceIn(0, rows - 1)).coerceIn(0, size - 1)
  }
}

/** The line under an item in the full list; equal while it reads the same, so an unchanged row is not drawn again. */
internal data class HouseholdRowLine(val text: String?, val tone: Tone) {
  enum class Tone { FRESH, NOTE, PLAIN }

  companion object {
    fun of(item: HouseholdItem, sync: HouseholdListSyncState, now: Long, use24: Boolean, showWho: Boolean): HouseholdRowLine {
      sync.arrivalLine(item, now, use24)?.let { return HouseholdRowLine(it, Tone.FRESH) }
      HouseholdListNotes.note(item)?.let { return HouseholdRowLine(it.text, Tone.NOTE) }
      if (!showWho) return HouseholdRowLine(null, Tone.PLAIN)
      val done = item.done.stamp
      return HouseholdRowLine(
          if (item.done.value) "Ticked by ${done.by}, ${HouseholdListTime.short(done.at, now, use24)}"
          else "${item.added.by}, ${HouseholdListTime.short(item.added.at, now, use24)}", Tone.PLAIN)
    }
  }
}

/**
 * The built rows' lines, kept while what they are made of stays the same: a scroll step works out only the lines of the
 * rows it adds, and a tick only the ticked item's. Composition only (main thread).
 */
internal class HouseholdRowLines(
    private val make: (HouseholdItem, HouseholdListSyncState, Long, Boolean, Boolean) -> HouseholdRowLine = HouseholdRowLine.Companion::of,
) {
  private data class Basis(val sync: HouseholdListSyncState, val now: Long, val use24: Boolean, val showWho: Boolean,
      val zone: String)
  private class Kept(val item: HouseholdItem, val line: HouseholdRowLine)

  private var basis: Basis? = null
  private val kept = HashMap<String, Kept>()

  fun line(item: HouseholdItem, sync: HouseholdListSyncState, now: Long, use24: Boolean, showWho: Boolean): HouseholdRowLine {
    val wanted = Basis(sync, now, use24, showWho, java.util.TimeZone.getDefault().id)
    if (wanted != basis) { basis = wanted; kept.clear() }
    kept[item.id]?.takeIf { it.item == item }?.let { return it.line }
    return make(item, sync, now, use24, showWho).also { kept[item.id] = Kept(item, it) }
  }
}
