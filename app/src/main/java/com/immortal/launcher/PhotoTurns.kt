/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import java.time.LocalDate

/**
 * A library with more photos than the frame takes at once shows another part of it every day. The choice depends only
 * on the photos and the day, so every read of one day gives the same list and the running show isn't swapped.
 */
internal object PhotoTurns {
  /** What the frame takes from a folder, and from a network share. */
  const val FOLDER_PHOTOS = 2000
  const val SHARE_PHOTOS = 1000
  /** Immich: the first page and the page of the day. */
  const val IMMICH_PHOTOS = 2000
  const val IMMICH_PAGE = 1000
  /** A walk stops here, so a huge drive can't hold the photo worker. */
  const val WALK_LIMIT = 20_000
  /** The last Immich page looked for, at 1000 photos a page. */
  const val LAST_PAGE = 100
  private const val TAG = "ImmortalDream"

  fun today(): Long = LocalDate.now().toEpochDay()

  /** [items] when they fit, else the [limit] whose turn it is on [day], in the order of [items]. */
  fun <T> choose(items: List<T>, limit: Int, day: Long, path: (T) -> String): List<T> {
    if (limit <= 0) return emptyList()
    if (items.size <= limit) return items
    val ranks = LongArray(items.size) { rank(path(items[it]), day) }
    val last = ranks.sortedArray()[limit - 1]
    return items.filterIndexed { i, _ -> ranks[i] <= last }.take(limit)
  }

  /**
   * [items] when they fit, else the [limit] whose turn it is on [day], in the order of [items]. Unlike [choose] the days
   * follow each other through a mixed order that stays the same, so nothing waits longer than it takes to go round once.
   */
  fun <T> inTurn(items: List<T>, limit: Int, day: Long, path: (T) -> String): List<T> {
    if (limit <= 0) return emptyList()
    val size = items.size
    if (size <= limit) return items
    val ranks = LongArray(size) { rank(path(items[it]), 0L) }
    val mixed = items.indices.sortedBy { ranks[it] }
    val days = (size + limit - 1) / limit
    // A share of the way round, not so many photos: one photo more doesn't move the turns.
    val from = (Math.floorMod(day, days.toLong()) * size / days).toInt()
    val chosen = BooleanArray(size)
    for (i in 0 until limit) chosen[mixed[(from + i) % size]] = true
    return items.filterIndexed { i, _ -> chosen[i] }
  }

  /** 64-bit FNV-1a of [path], then mixed with [day] (splitmix64), so two days have nothing in common. */
  private fun rank(path: String, day: Long): Long {
    var h = -3750763034362895579L
    for (c in path) h = (h xor c.code.toLong()) * 1099511628211L
    h += day * -7046029254386353131L
    h = (h xor (h ushr 30)) * -4658895280553007687L
    h = (h xor (h ushr 27)) * -7723592293110705685L
    return h xor (h ushr 31)
  }

  /** The page from [first] to [last] whose turn it is on [day]; after the last comes the first again. */
  fun page(day: Long, first: Int, last: Int): Int = first + Math.floorMod(day, (last - first + 1).toLong()).toInt()

  /** The last page that [exists], given that [first] does; asks for about a dozen at most. */
  fun lastPage(first: Int, limit: Int = LAST_PAGE, exists: (Int) -> Boolean): Int {
    var known = first
    var beyond = maxOf(limit, first) + 1
    var step = 1
    while (known + step < beyond) {
      if (exists(known + step)) { known += step; step *= 2 } else beyond = known + step
    }
    while (beyond - known > 1) {
      val middle = (known + beyond) / 2
      if (exists(middle)) known = middle else beyond = middle
    }
    return known
  }

  /**
   * After the first read of a start, which stops at [limit] so that photos show soon: true when the library may have
   * more, and the turns are still to be read. Logs how long the first photos took.
   */
  fun moreThan(source: String, found: Int, limit: Int, startedNs: Long): Boolean {
    if (found < limit) return false
    Log.i(TAG, "photo turns: $source, first $found in ${(System.nanoTime() - startedNs) / 1_000_000} ms; the rest comes later")
    return true
  }

  /** One line per read of a library that is too big, for measuring the walk. Counts only, no names. */
  fun report(source: String, found: Int, taken: Int, cut: Boolean, startedNs: Long) {
    Log.i(TAG, "photo turns: $source has $found, showing $taken, read in ${(System.nanoTime() - startedNs) / 1_000_000} ms" +
        if (cut) "; stopped at the limit, there is more" else "")
  }
}
