/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What the banner of one due moment knows besides its reminder. A new moment starts with a new one. Pure. */
internal data class ReminderBannerState(
    /** It couldn't be ticked off or put off and is still due: the banner says so. */
    val failed: Boolean = false,
) {
  /** Done or moved meanwhile isn't a failure: the banner is leaving. */
  fun answered(r: ReminderResult): ReminderBannerState =
      copy(failed = r is ReminderResult.Refused && r.code != ReminderOps.MOVED && r.code != "unknown_reminder")
}

/**
 * Every button of a banner acts through this one, made when the banner takes a new moment. While it appears a tap does
 * nothing: it was meant for the reminder that was here before, and nobody has read this one. By the clock and not by the
 * animation, which can be switched off.
 */
internal class ReminderTapPause(private val nowMs: () -> Long) {
  private val since = nowMs()

  fun tap(action: () -> Unit) { if (nowMs() - since >= APPEAR_MS) action() }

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
