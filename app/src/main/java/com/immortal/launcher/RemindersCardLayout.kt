/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * What the Reminders card of a personal Home draws in the room it has: whole rows only, and a last line that opens the
 * list when it holds more. Pure; sizes are the ones [PersonalRemindersCard] draws.
 */
internal data class RemindersCardLayout(val rows: Int, val more: Int) {
  /** "and 3 more", or "3 reminders" where not even one row fits; null when nothing is left out. */
  val line: String? get() = when {
    more == 0 -> null
    rows > 0 -> "and $more more"
    else -> if (more == 1) "1 reminder" else "$more reminders"
  }

  companion object {
    const val ROW_DP = 52f
    const val ROW_GAP_DP = 6f
    const val PILL_GAP_DP = 12f
    /** Two lines of what went wrong with a tick, the highest a row gets. */
    private const val ROW_TEXT_SP = 40f
    private const val PILL_PADDING_DP = 16f
    private const val PILL_TEXT_SP = 26f
    private const val SHOW_TEXT_SP = 30f
    private const val SHOW_PADDING_DP = 20f

    /** For [heightDp] under the heading. The pill about private ones keeps its place; [canReveal] puts "Show" in it. */
    fun of(card: ReminderVisibility.HomeCard, heightDp: Float, fontScale: Float, canReveal: Boolean): RemindersCardLayout {
      val room = heightDp - if (card.privateHidden > 0) PILL_GAP_DP + pillDp(fontScale, canReveal) else 0f
      val row = maxOf(ROW_DP, ROW_TEXT_SP * fontScale)
      val fits = ((room + ROW_GAP_DP) / (row + ROW_GAP_DP)).toInt().coerceAtLeast(0)
      val all = minOf(fits, card.rows.size)
      if (card.more(all) == 0) return RemindersCardLayout(all, 0)
      // The line takes the place of a row.
      val rows = minOf(fits - 1, card.rows.size).coerceAtLeast(0)
      return RemindersCardLayout(rows, card.more(rows))
    }

    private fun pillDp(fontScale: Float, canReveal: Boolean): Float =
        PILL_PADDING_DP + if (canReveal) maxOf(ROW_DP, SHOW_PADDING_DP + SHOW_TEXT_SP * fontScale) else PILL_TEXT_SP * maxOf(1f, fontScale)
  }
}
