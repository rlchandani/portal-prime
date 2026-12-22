/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log

/**
 * One calendar document's shared work allowance. A feed is outside input of up to 8 MB, so what it can make the Portal do
 * is limited here in one place, far above any real calendar (a busy work account is about 5,000 events and 2,000
 * exceptions). Running out of one kind leaves the rest of that kind out; everything already read is kept. [finish] logs
 * how much was left out, never what.
 */
internal class CalendarWork(private val report: (String) -> Unit = { Log.w("CalendarFeed", it) }) {
  enum class Kind(val limit: Int) {
    EVENTS(50_000),
    /** EXDATE values. */
    EXCLUSIONS(50_000),
    /** Moved or cancelled instances (RECURRENCE-ID). */
    REPLACEMENTS(50_000),
    ZONE_BLOCKS(500),
    /** Changes, and months looked through for them, over all VTIMEZONE blocks. A usual block needs about 400. */
    ZONE_STEPS(200_000),
    /** Calendar steps while repeating events are expanded: an old daily series needs about 450. */
    REPEAT_STEPS(6_000_000),
  }

  private val used = IntArray(Kind.entries.size)
  private val leftOut = LongArray(Kind.entries.size)

  /** False when [amount] more would pass the limit; nothing is used then. */
  fun spend(kind: Kind, amount: Int = 1): Boolean {
    val ok = amount.toLong() + used[kind.ordinal] <= kind.limit
    if (ok) used[kind.ordinal] += amount else leftOut(kind, amount)
    return ok
  }

  fun leftOut(kind: Kind, amount: Int) { leftOut[kind.ordinal] += amount.toLong() }

  fun finish() {
    val over = Kind.entries.filter { leftOut[it.ordinal] > 0 }
    if (over.isNotEmpty()) report("feed over its limits; left out " + over.joinToString { "${it.name} ${leftOut[it.ordinal]}" })
  }
}
