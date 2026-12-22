/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.TimeZone

/**
 * Small Control Center bookkeeping, pure and unit-tested (CcSinceTest): when a device last changed, and
 * which alerts have already been announced.
 */
internal object CcSince {
  private const val WEEK_DAYS = 6
  private const val DAY_MS = 86_400_000L

  /** "7:31 pm" today; "Yesterday 7:31 pm"; "Tue 7:31 pm" within the week; "Nov 22" before that. */
  fun label(changedMs: Long, nowMs: Long, time: (Long) -> String, zone: TimeZone = TimeZone.getDefault()): String {
    val days = dayIndex(nowMs, zone) - dayIndex(changedMs, zone)
    return when {
      days <= 0 -> time(changedMs)
      days == 1L -> "Yesterday ${time(changedMs)}"
      days <= WEEK_DAYS -> "${CcDateFormats.format("EEE", changedMs)} ${time(changedMs)}"
      else -> CcDateFormats.format("MMM d", changedMs)
    }
  }

  /** Days on the local calendar, counted through New Year (year and day-of-year left a gap there). */
  private fun dayIndex(ms: Long, zone: TimeZone): Long = Math.floorDiv(ms + zone.getOffset(ms), DAY_MS)

  /**
   * The ids already announced, bounded: everything still active is kept (so a reconnect never re-announces it),
   * plus the most recent others up to [cap]. Was an ever-growing union (ids carry last_changed, so every new event
   * added one for the life of the process).
   */
  fun seen(previous: Set<String>?, active: List<String>, cap: Int = SEEN_CAP): Set<String> {
    val next = LinkedHashSet<String>()
    previous?.let(next::addAll)
    active.forEach { next.remove(it); next.add(it) }
    if (next.size <= cap) return next
    val keep = active.toHashSet()
    val iterator = next.iterator()
    var excess = next.size - cap
    while (excess > 0 && iterator.hasNext()) {
      if (iterator.next() !in keep) { iterator.remove(); excess-- }
    }
    return next
  }

  const val SEEN_CAP = 512
}
