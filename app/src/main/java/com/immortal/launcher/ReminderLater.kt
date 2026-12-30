/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What the banner of one due moment knows besides its reminder. A new moment starts with a new one. Pure. */
internal data class ReminderBannerState(
    /** False while it appears: a tap then was meant for the reminder that was here before it, and nobody has read this one. */
    val ready: Boolean = false,
    /** It couldn't be ticked off or put off and is still due: the banner says so. */
    val failed: Boolean = false,
) {
  /** Runs what a button does, for every button; not while the banner appears. */
  fun tap(action: () -> Unit) { if (ready) action() }

  /** Done or moved meanwhile isn't a failure: the banner is leaving. */
  fun answered(r: ReminderResult): ReminderBannerState =
      copy(failed = r is ReminderResult.Refused && r.code != ReminderOps.MOVED && r.code != "unknown_reminder")

  companion object {
    const val APPEAR_MS = 360
  }
}

/** The two ways to put a due reminder off, counted from the tap. */
internal enum class ReminderLater(val label: String, val delayMs: Long) {
  TEN_MINUTES("In 10 min", 10 * 60_000L),
  AN_HOUR("In an hour", 60 * 60_000L),
  ;

  companion object {
    /** The buttons a banner has: only where it may show the title, like Done. */
    fun offered(on: Boolean, showTitle: Boolean): List<ReminderLater> = if (on && showTitle) ReminderLater.entries else emptyList()
  }
}
