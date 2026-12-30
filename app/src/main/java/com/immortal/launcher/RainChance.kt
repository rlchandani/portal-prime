/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What "Chance of rain" adds to the high and low on Home's Weather card, and when. Pure. */
internal object RainChance {
  /** Where the high and low stand in the card: the line's width, and its bottom from the top of the scrolling part. */
  data class Room(val widthPx: Int, val bottomPx: Int)

  /**
   * Today's highest chance of rain in percent. Today is the forecast's first day until midnight at its location; null
   * after that, when the end of that day is unknown, and when the forecast has no chance or no numbers for it.
   */
  fun today(forecast: Weather.Forecast?, nowMillis: Long): Int? {
    val endsAt = forecast?.endsAt ?: return null
    return if (nowMillis < endsAt) forecast.today?.rainChance else null
  }

  fun line(range: String, chance: Int): String = "$range · Rain $chance%"

  /** Whether a line [textPx] wide is seen whole, on one line, without scrolling; no while anything is unmeasured. */
  fun fits(textPx: Int, room: Room?, viewportPx: Int): Boolean =
      room != null && viewportPx > 0 && textPx <= room.widthPx && room.bottomPx <= viewportPx
}
