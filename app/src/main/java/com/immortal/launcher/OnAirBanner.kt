/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The words of the on-air banner ([IntercomOnAirOverlay]) and the room they get. Whoever listens chooses the names, so they
 * may never push Stop off the screen: what is left beside Stop and the time is theirs, two lines at most. Pure.
 */
internal object OnAirBanner {
  /** [who] is bold, [rest] follows it. */
  data class Words(val who: String, val rest: String, val sp: Float, val maxWidthDp: Float)

  const val TIME_SP = 25f
  const val STOP_SP = 22f
  private const val TEXT_SP = 25f
  /** Where the words don't fit at the usual size: upright with large text, or with several names. */
  private const val SMALL_SP = 20f
  /** Everything beside the words, the time and Stop: the banner's padding, the dot, the microphone and the gaps. */
  private const val FIXED_DP = 156f
  private const val SCREEN_EDGES_DP = 32f
  /** "120:30", the longest time there is. */
  private const val TIME_CHARS = 6
  private const val STOP_MIN_DP = 110f
  private const val STOP_PADDING_DP = 56f
  /** Mean width of a letter and of a digit, and how full a wrapped line gets. */
  private const val LETTER = 0.53f
  private const val DIGIT = 0.6f
  private const val WRAPPED = 0.85f
  private const val SHORTEST_NAME = 5

  fun stopWidthDp(fontScale: Float): Float = maxOf(STOP_MIN_DP, STOP_PADDING_DP + 4 * STOP_SP * fontScale * DIGIT)

  /** The banner without its words. */
  fun besideDp(fontScale: Float): Float = FIXED_DP + TIME_CHARS * TIME_SP * fontScale * DIGIT + stopWidthDp(fontScale)

  fun words(names: List<String>, screenDp: Float, fontScale: Float): Words {
    val width = (screenDp - SCREEN_EDGES_DP - besideDp(fontScale)).coerceAtLeast(0f)
    val rest = (if (names.size > 1) " are" else " is") + " listening to this room"
    fun letters(sp: Float) = (2 * width * WRAPPED / (sp * fontScale * LETTER)).toInt() - rest.length
    val whole = who(names, Int.MAX_VALUE)
    return if (whole.length <= letters(TEXT_SP)) Words(whole, rest, TEXT_SP, width)
    else Words(who(names, letters(SMALL_SP)), rest, SMALL_SP, width)
  }

  /** "Den", "Den and Hall", "Den and 2 others"; the first name is cut so that it is [max] letters at most. */
  fun who(names: List<String>, max: Int): String {
    val first = names.firstOrNull().orEmpty()
    if (names.size == 2) "$first and ${names[1]}".takeIf { it.length <= max }?.let { return it }
    val others = names.size - 1
    val more = if (others < 1) "" else " and $others other" + if (others > 1) "s" else ""
    val room = (max - more.length).coerceAtLeast(SHORTEST_NAME)
    return (if (first.length > room) first.take(room - 1).trimEnd() + "…" else first) + more
  }
}
