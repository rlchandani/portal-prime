/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlin.math.ceil

/**
 * How much of the household list fits its Home card: whole rows only, and the last line (sync state,
 * notice or the toast with Undo) always keeps its place. The answer depends on the card and the font,
 * never on the items, so ticking one moves no row. Pure (HouseholdListCardLayoutTest).
 *
 * All sizes in a [Fit] are dp of the card as measured; the widget draws its body [Fit.scale] smaller.
 */
internal object HouseholdListCardLayout {
  const val PADDING_DP = 30f
  const val HEADING_DP = 32f
  const val HEADING_GAP_DP = 22f
  const val ROW_DP = 88f
  /** The box to tick on a card drawn at full scale; a denser card passes its own larger number to [fit]. */
  const val TOUCH_DP = 64f
  const val MORE_GAP_DP = 12f
  /** A notice longer than this many lines ends in "…", so it can't push into the rows. */
  const val NOTICE_LINES = 3

  /** The line that says how many are open: the approved large number, a plain line, or the card's [title]. */
  enum class Count(val lineSp: Float, val gapDp: Float) { LARGE(70f, 8f), SMALL(30f, 6f), TITLE(0f, 0f) }

  data class Fit(
      val scale: Float,
      val count: Count,
      val rows: Int,
      val rowDp: Float,
      /** Whether "and N more" has a place below the rows; the count always says the total. */
      val moreFits: Boolean,
      /** Whether one row more than [rows] fits in the place of "and 1 more". */
      val oneMoreFits: Boolean,
      /** The box to tick: 64 dp of the real screen, in the card's dp. */
      val touchDp: Float,
      val countDp: Float,
      val moreDp: Float,
      val footerDp: Float,
  )

  /** How many open and ticked items get a row, and the N of "and N more" (0: not said). */
  data class Shown(val open: Int, val done: Int, val more: Int)

  /** Rows a card should show at least, with which count line, and how far type may shrink for it. */
  private class Wish(val rows: Int, val count: Count, val minScale: Float)

  private val WISHES = listOf(
      Wish(2, Count.LARGE, 0.8f),
      Wish(2, Count.SMALL, HomeWidgetScale.MIN),
      Wish(1, Count.LARGE, HomeWidgetScale.MIN),
      Wish(1, Count.SMALL, HomeWidgetScale.MIN),
      Wish(1, Count.TITLE, HomeWidgetScale.MIN),
  )
  /** Rows when the card's height is not known. */
  private const val UNMEASURED_ROWS = 4

  /** [touchDp] is the smallest box to tick in the card's own dp: more than 64 where cards are drawn denser. */
  fun fit(widthDp: Float, heightDp: Float, fontScale: Float, touchDp: Float = TOUCH_DP): Fit {
    // Never larger than approved: extra room shows more items, which is what a list is for.
    val base = HomeWidgetScale.of(widthDp, heightDp).coerceAtMost(1f)
    if (!heightDp.isFinite() || heightDp <= 0f) {
      return build(base, Count.LARGE, UNMEASURED_ROWS, widthDp, null, fontScale, touchDp)
    }
    val body = (heightDp - 2 * PADDING_DP - HEADING_DP - HEADING_GAP_DP).coerceAtLeast(0f)
    for (wish in WISHES) {
      var percent = (base * 100).toInt()
      while (percent >= wish.minScale * 100 || percent == (base * 100).toInt()) {
        val scale = percent / 100f
        val room = body - countDp(wish.count, scale, fontScale) - footerDp(scale, widthDp, fontScale)
        if (room >= wish.rows * minRowDp(scale, fontScale, touchDp)) {
          return build(scale, wish.count, wish.rows, widthDp, room, fontScale, touchDp)
        }
        percent--
      }
    }
    // Too small even for one whole row: it gets what the last line leaves.
    val footer = footerDp(HomeWidgetScale.MIN, widthDp, fontScale)
    return Fit(HomeWidgetScale.MIN, Count.TITLE, 1, (body - footer).coerceAtLeast(0f), moreFits = false,
        oneMoreFits = false, touchDp = touchDp, countDp = 0f, moreDp = moreDp(HomeWidgetScale.MIN, fontScale), footerDp = footer)
  }

  /** The card's heading: its name, or how many are open where the card has no line for that. */
  fun title(open: Int, fit: Fit): String = if (fit.count == Count.TITLE && open > 0) "$open to get" else "Household list"

  /** Open items first; ticked ones ([showDone]) only fill rows that are left. */
  fun shown(open: Int, done: Int, showDone: Boolean, fit: Fit): Shown {
    if (fit.oneMoreFits && open == fit.rows + 1) return Shown(open, 0, 0)
    val openRows = minOf(open, fit.rows)
    return Shown(openRows, if (showDone) minOf(done, fit.rows - openRows) else 0,
        if (fit.moreFits) open - openRows else 0)
  }

  /** [room] is what the rows and "and N more" may use together; null when the height is not known. */
  private fun build(scale: Float, count: Count, atLeast: Int, widthDp: Float, room: Float?, fontScale: Float,
                    touchDp: Float): Fit {
    val min = minRowDp(scale, fontScale, touchDp)
    val full = maxOf(ROW_DP * scale, min)
    val more = moreDp(scale, fontScale)
    val most = if (room == null) atLeast else maxOf(atLeast, (room / full).toInt())
    // For "and N more" rows give up a little height, or the last of many rows, but not one of the first few.
    val rows = if (room != null && most > atLeast && room - more < most * min) most - 1 else most
    val moreFits = room == null || room - more >= rows * min
    val oneMoreFits = room != null && moreFits && room >= (rows + 1) * min
    // Every row is low enough for that extra one from the start, so no row moves when it comes or goes.
    val rowDp = when {
      room == null -> full
      oneMoreFits -> minOf(full, (room - more) / rows, room / (rows + 1))
      else -> minOf(full, (if (moreFits) room - more else room) / rows)
    }
    return Fit(scale, count, rows, rowDp, moreFits, oneMoreFits, touchDp, countDp(count, scale, fontScale), more,
        footerDp(scale, widthDp, fontScale))
  }

  private fun countDp(count: Count, scale: Float, fontScale: Float) = (count.lineSp * fontScale + count.gapDp) * scale

  private fun moreDp(scale: Float, fontScale: Float) = (MORE_GAP_DP + 26f * fontScale) * scale

  /** The box to tick, or the name over "Just now, ..." where that is taller (large font). */
  private fun minRowDp(scale: Float, fontScale: Float, touchDp: Float) =
      maxOf(touchDp, (36f + 24f) * fontScale * scale)

  /** The tallest last line: the toast (two lines or its button), a sync warning in its box, or a notice. */
  private fun footerDp(scale: Float, widthDp: Float, fontScale: Float): Float {
    val width = (if (widthDp.isFinite() && widthDp > 0f) widthDp else HomeWidgetScale.BASE_WIDTH_DP) - 2 * PADDING_DP
    val line = 26f * fontScale
    val toast = maxOf(52f, 30f * fontScale + 20f, 2 * line) + 16f
    val warning = lines(WARNING_CHARS, width / scale - 66f, fontScale) * line + 24f
    val notice = lines(NOTICE_CHARS, width / scale, fontScale) * line
    return maxOf(toast, warning, notice) * scale
  }

  private fun lines(chars: Int, widthDp: Float, fontScale: Float): Int =
      ceil(chars * CHAR_DP * fontScale / widthDp.coerceAtLeast(1f)).toInt().coerceIn(1, NOTICE_LINES)

  /** The longest sync warning and catch-up notice (HouseholdListSyncStatus), and a 20 sp letter's width. */
  private const val WARNING_CHARS = 40
  private const val NOTICE_CHARS = 82
  private const val CHAR_DP = 10f
}
