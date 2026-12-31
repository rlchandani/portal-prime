/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.DateFormatSymbols
import java.util.Locale

/** A countdown's date in words, the same on every screen that lists countdowns, and the room its row needs. Pure. */
internal object CountdownText {
  /** Under a one-time date that has passed, in both countdown forms. */
  const val OVER = "This date is over. The countdown stays in your list, but Home doesn’t show it."

  /** "Use 4 March 2027": the button that moves a date that is over to [next]. */
  fun use(next: CountdownDraft, locale: Locale = Locale.getDefault()): String = "Use " +
      date(next.month.toIntOrNull() ?: 0, next.day.toIntOrNull() ?: 0, next.year.toIntOrNull() ?: 0, locale).removeSuffix(" · once")

  /** "4 March · every year", "4 March 2027 · once". A saved date that does not exist (31 April) is shown as saved. */
  fun date(month: Int, day: Int, year: Int, locale: Locale = Locale.getDefault()): String {
    if (month !in 1..12 || day !in 1..31) return "Unknown date"
    val name = DateFormatSymbols.getInstance(locale).months[month - 1]
    return if (year > 0) "$day $name $year · once" else "$day $name · every year"
  }

  /**
   * Whether Change and Remove fit beside the words in a Tools row [widthDp] wide: their padding and gaps (136 dp, fixed),
   * their two labels (171) and at least 320 for the words, both growing with the text size.
   */
  fun buttonsBeside(widthDp: Float, fontScale: Float): Boolean = widthDp >= 136f + (171f + 320f) * fontScale
}
