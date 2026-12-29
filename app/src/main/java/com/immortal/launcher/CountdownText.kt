/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.DateFormatSymbols
import java.util.Locale

/** A countdown's date in words, the same on every screen that lists countdowns. Pure. */
internal object CountdownText {
  /** "4 March · every year", "4 March 2027 · once". A saved date that does not exist (31 April) is shown as saved. */
  fun date(month: Int, day: Int, year: Int, locale: Locale = Locale.getDefault()): String {
    if (month !in 1..12 || day !in 1..31) return "Unknown date"
    val name = DateFormatSymbols.getInstance(locale).months[month - 1]
    return if (year > 0) "$day $name $year · once" else "$day $name · every year"
  }
}
