/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Intent
import java.util.Calendar

/**
 * Android delivers every overdue alarm at once when the clock jumps forward, so a Portal that lost its clock in a
 * power cut would ring this morning's alarm the moment the time is set, at ten at night. Each alarm therefore carries
 * the time it was meant for.
 */
internal object AlarmLateness {
  const val EXTRA_DUE = "due_ms"

  fun tooLate(intent: Intent, hour: Int, minute: Int): Boolean =
      tooLate(intent.getLongExtra(EXTRA_DUE, 0L), hour, minute, Calendar.getInstance())

  /** Pure. [dueMs] is 0 for an alarm armed by a version that didn't say; its last time of day before now stands in. */
  fun tooLate(dueMs: Long, hour: Int, minute: Int, now: Calendar): Boolean {
    val due = if (dueMs > 0L) dueMs else lastTimeBefore(hour, minute, now)
    return now.timeInMillis - due > AlarmLedger.LATE_MS
  }

  private fun lastTimeBefore(hour: Int, minute: Int, now: Calendar): Long {
    for (back in 0..1) {
      val at = (now.clone() as Calendar).apply {
        add(Calendar.DAY_OF_YEAR, -back)
        set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
      }.timeInMillis
      // Delivered a moment early (the clock was just set back a little) is still today's.
      if (at <= now.timeInMillis + EARLY_MS) return at
    }
    return now.timeInMillis
  }

  private const val EARLY_MS = 60_000L
}
