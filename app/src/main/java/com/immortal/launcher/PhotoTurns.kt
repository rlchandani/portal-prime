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

  /** [items] when they fit, else the [limit] whose turn it is on [day], in the order of [items]: what the frame takes. */
  fun <T> choose(items: List<T>, limit: Int, day: Long, path: (T) -> String): List<T> =
      turn(items, limit, day, ENGINE_ROUNDS, path)

  /** The same for what a web style takes out of the frame's photos. */
  fun <T> inTurn(items: List<T>, limit: Int, day: Long, path: (T) -> String): List<T> =
      turn(items, limit, day, FRAME_ROUNDS, path)

  /**
   * The photos stand in a mixed order that is always the same ([rank]), and each day takes the next window of it, so
   * everything gets its turn once in a round. Nothing is remembered: the day is the position, the paths are the order.
   *
   * A round has a prime number of days. So a frame that runs only on Saturdays, or every other day, goes through all of
   * it too; and as the two sizes of round are never the same ([others]), a web style gets through all of a library of
   * which the frame itself takes a part each day.
   */
  private fun <T> turn(items: List<T>, limit: Int, day: Long, others: Set<Int>, path: (T) -> String): List<T> {
    if (limit <= 0) return emptyList()
    if (items.size <= limit) return items
    val ranks = LongArray(items.size) { rank(path(items[it])) }
    val mixed = items.indices.sortedBy { ranks[it] }
    val days = round((items.size + limit - 1) / limit, others)
    // Half a round further each day: neighbouring windows overlap.
    val window = Math.floorMod(Math.floorMod(day, days.toLong()) * (days / 2), days.toLong())
    // A share of the way, not so many photos: one photo more moves each window by one at most.
    val from = (window * (items.size - limit) / (days - 1)).toInt()
    val chosen = BooleanArray(items.size)
    for (i in from until from + limit) chosen[mixed[i]] = true
    return items.filterIndexed { i, _ -> chosen[i] }
  }

  /** What [inTurn] goes round in, and what [choose] does. 7 is in neither: each weekday would have its own photos. */
  private val ENGINE_ROUNDS = setOf(3, 7, 11)
  private val FRAME_ROUNDS = setOf(5, 7, 13)

  /** The smallest odd prime from [needed] days on that isn't one of [others]. */
  private fun round(needed: Int, others: Set<Int>): Int = generateSequence(3) { it + 2 }
      .first { n -> n >= needed && n !in others && (3..n / 3 step 2).none { n % it == 0 } }

  /** 64-bit FNV-1a of [path], then mixed (splitmix64). */
  private fun rank(path: String): Long {
    var h = -3750763034362895579L
    for (c in path) h = (h xor c.code.toLong()) * 1099511628211L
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
