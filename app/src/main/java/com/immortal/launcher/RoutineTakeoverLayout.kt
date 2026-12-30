/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Immutable

/**
 * The sizes of the full-screen picture routine (pure, so every screen is JVM-tested).
 *
 * The Portal+ (both ways up) and the turned Mini keep the original numbers. Only the upright Mini
 * ([LayoutClass.COMPACT_PORTRAIT], 800 dp wide) is laid out anew: the children's tabs go below the name and clock, and
 * the cards stand two in a row (three from seven cards on) instead of up to five.
 *
 * Text widths are estimates on the wide side: a wrong one makes a text a little smaller, never cut off.
 */
internal object RoutineTakeoverLayout {
  const val SIDE_DP = 24
  const val TOP_DP = 36
  const val BOTTOM_DP = 24
  const val GRID_GAP_DP = 12
  const val FOOTER_DP = 92
  const val LABEL_SP = 64
  const val CLOCK_SP = 84

  // The upright Mini only.
  const val HEADER_GAP_DP = 28
  const val TABS_GAP_DP = 16
  const val TAB_GAP_DP = 12
  const val TAB_HEIGHT_DP = 88
  /** A tab without its text: 12 dp + the 64 dp face + 14 dp gap + 26 dp. */
  const val TAB_CHROME_DP = 116
  private const val TAB_NAME_SP = 30
  private const val MIN_TAB_NAME_SP = 18
  private const val NAME_SP = 54
  private const val MIN_NAME_SP = 30
  private const val MIN_LABEL_SP = 20
  private const val WIDEST_CLOCK = "12:45"
  private const val CARD_WIDTH_DP = 380 // one or two cards don't stretch across the room
  private const val LOW_CARD_DP = 200

  const val CHEER_GAP_DP = 22
  private const val CHEER_PICTURE_DP = 150f
  private const val MIN_CHEER_PICTURE_DP = 120f
  private const val CHEER_TITLE_SP = 150
  private const val MIN_CHEER_TITLE_SP = 60

  private const val DOES_NOT_FIT = Int.MAX_VALUE

  fun upright(cls: LayoutClass): Boolean = cls == LayoutClass.COMPACT_PORTRAIT

  /** The font size, the line height that goes with it, and how many lines the text may take. */
  data class Type(val sp: Int, val lineSp: Int, val maxLines: Int)

  /** How the cards stand in the space of [widthDp] × [cardHeightDp] per row; every size inside a card is in dp. */
  @Immutable
  data class Grid(
      val upright: Boolean,
      val rows: List<Int>,
      val columns: Int,
      val widthDp: Float,
      val cardWidthDp: Float,
      val cardHeightDp: Float,
      val dense: Boolean,
      val cornerDp: Int,
      val padXDp: Int,
      val padYDp: Int,
      val gapDp: Int,
      val pictureMaxDp: Float,
      val pictureMinDp: Int,
      val checkDp: Int,
      val checkPadDp: Int,
      val checkMarkSp: Int,
  )

  fun grid(upright: Boolean, widthDp: Float, heightDp: Float, cards: Int): Grid {
    val columns = when {
      cards <= 1 -> 1
      !upright -> if (cards <= 5) cards else (cards + 1) / 2
      cards <= 6 -> 2
      else -> 3
    }
    val rows = (0 until cards step columns).map { minOf(columns, cards - it) }
    val width = if (cards <= 2) minOf(widthDp, (CARD_WIDTH_DP * cards + GRID_GAP_DP * (cards - 1)).toFloat()) else widthDp
    val cardWidth = (width - GRID_GAP_DP * (columns - 1)) / columns
    val cardHeight = (heightDp - GRID_GAP_DP * (rows.size - 1)) / rows.size.coerceAtLeast(1)
    val dense = if (upright) rows.size > 2 else cards > 5
    val small = upright && columns == 3
    // Three rows under two rows of tabs and a long name: less air, so that picture and label both stay.
    val low = upright && cardHeight < LOW_CARD_DP
    val check = if (small) 56 else if (dense) 72 else 84
    val checkPad = if (small) 10 else if (dense) 16 else 22
    // Upright rows are low, so the picture would slide under the tick circle in the corner: keep it beside the circle.
    val pictureMax = if (upright && rows.size > 1) minOf(250f, cardWidth - 2 * (check + checkPad)) else 250f
    return Grid(upright, rows, columns, width, cardWidth, cardHeight, dense,
        cornerDp = if (dense) 28 else 32,
        padXDp = if (small) 8 else if (dense) 12 else 6,
        padYDp = if (low) 10 else if (small) 14 else if (dense) 18 else 24,
        gapDp = if (low) 6 else if (small) 10 else if (dense) 14 else 30,
        pictureMaxDp = pictureMax,
        pictureMinDp = if (low) 56 else if (small) 64 else 80,
        checkDp = check, checkPadDp = checkPad, checkMarkSp = if (small) 30 else 40)
  }

  /**
   * A card's label. It stays 64 sp (readable from 3 m) wherever it fits. On the upright Mini it gets smaller only until
   * no word is broken, nothing is cut off and the picture above it keeps [Grid.pictureMinDp].
   */
  fun label(grid: Grid, text: String, fontScale: Float): Type {
    if (!grid.upright) return Type(LABEL_SP, 70, if (grid.dense) 1 else 2)
    val width = grid.cardWidthDp - 2 * grid.padXDp
    val fitting = (LABEL_SP downTo MIN_LABEL_SP step 2).map { Type(it, lineOf(it), 2) }
        .filter { lines(text, it.sp, fontScale, width) <= it.maxLines }
    return fitting.firstOrNull { pictureDp(grid, text, it, fontScale) >= grid.pictureMinDp }
        ?: fitting.lastOrNull()
        ?: Type(MIN_LABEL_SP, lineOf(MIN_LABEL_SP), 2)
  }

  /** The picture's side once [type] has taken its lines, dp. */
  fun pictureDp(grid: Grid, text: String, type: Type, fontScale: Float): Float {
    val room = grid.cardHeightDp - 2 * grid.padYDp - grid.gapDp - labelHeightDp(grid, text, type, fontScale)
    return room.coerceIn(0f, pictureMaxDp(grid, text, type, fontScale))
  }

  /**
   * The largest picture over this label. A single upright row is high enough for the full size, but a tall label pushes
   * the picture up to the tick circle: then it stays below the circle, or gets small enough to stand beside it.
   */
  fun pictureMaxDp(grid: Grid, text: String, type: Type, fontScale: Float): Float {
    if (!grid.upright || grid.rows.size > 1) return grid.pictureMaxDp
    val circle = grid.checkPadDp + grid.checkDp
    val beside = grid.cardWidthDp - 2 * circle
    // Picture and label stand in the middle of the card, so what is free above the picture is free below the label too.
    val below = grid.cardHeightDp - 2 * circle - grid.gapDp - labelHeightDp(grid, text, type, fontScale)
    return maxOf(beside, below).coerceIn(0f, grid.pictureMaxDp)
  }

  private fun labelHeightDp(grid: Grid, text: String, type: Type, fontScale: Float): Float =
      lines(text, type.sp, fontScale, grid.cardWidthDp - 2 * grid.padXDp).coerceAtMost(type.maxLines) * type.lineSp * fontScale

  /** The width kept for the clock, the same at every hour, so the name beside it never wraps anew. */
  fun clockWidthDp(fontScale: Float): Float = widthDp(WIDEST_CLOCK, CLOCK_SP, fontScale)

  /** The width the upright name gets beside the clock. */
  fun nameWidthDp(contentDp: Float, fontScale: Float): Float = contentDp - HEADER_GAP_DP - clockWidthDp(fontScale)

  /** The upright routine name: at most two lines, smaller only when a word or a third line wouldn't fit. */
  fun name(text: String, contentDp: Float, fontScale: Float): Type {
    val width = nameWidthDp(contentDp, fontScale)
    val sp = (NAME_SP downTo MIN_NAME_SP step 2).firstOrNull { lines(text, it, fontScale, width) <= 2 } ?: MIN_NAME_SP
    return Type(sp, lineOf(sp), 2)
  }

  /** The upright tabs: as many in a row as show every name at full size, and at least two. */
  data class Tabs(val perRow: Int, val tabWidthDp: Float, val nameSp: Int)

  fun tabs(names: List<String>, contentDp: Float, fontScale: Float): Tabs {
    fun tabWidth(perRow: Int) = (contentDp - TAB_GAP_DP * (perRow - 1)) / perRow
    fun fits(perRow: Int, sp: Int) = names.all { widthDp(it, sp, fontScale) <= tabWidth(perRow) - TAB_CHROME_DP }
    val perRow = (names.size downTo 3).firstOrNull { fits(it, TAB_NAME_SP) } ?: 2
    val sp = (TAB_NAME_SP downTo MIN_TAB_NAME_SP).firstOrNull { fits(perRow, it) } ?: MIN_TAB_NAME_SP
    return Tabs(perRow, tabWidth(perRow), sp)
  }

  /** The "All done!" screen: [columns] pictures of [pictureDp] in a row, and the size of its title. */
  data class Cheer(val columns: Int, val pictureDp: Float, val titleSp: Int, val titleLineSp: Int)

  /**
   * Everything keeps its full size where it fits. Else the pictures get a little smaller in their one row, or, when that
   * would make them tiny, stand in two rows; the title gets smaller until it stays on one line.
   */
  fun cheer(cards: Int, title: String, windowDp: Float, fontScale: Float): Cheer {
    val content = windowDp - 2 * SIDE_DP
    fun side(columns: Int) = ((content - CHEER_GAP_DP * (columns - 1)) / columns).coerceIn(0f, CHEER_PICTURE_DP)
    val one = cards.coerceAtLeast(1)
    val columns = if (side(one) >= MIN_CHEER_PICTURE_DP) one else (one + 1) / 2
    // The estimate is on the wide side, so the title may use the whole window before it has to shrink.
    val sp = if (widthDp(title, CHEER_TITLE_SP, fontScale) <= windowDp) CHEER_TITLE_SP
        else (CHEER_TITLE_SP downTo MIN_CHEER_TITLE_SP).firstOrNull { widthDp(title, it, fontScale) <= content } ?: MIN_CHEER_TITLE_SP
    return Cheer(columns, side(columns), sp, (sp * 160 + CHEER_TITLE_SP - 1) / CHEER_TITLE_SP)
  }

  private fun lineOf(sp: Int) = (sp * 70 + LABEL_SP - 1) / LABEL_SP

  /** How many lines [text] takes when wrapped at its spaces; [DOES_NOT_FIT] when a single word is too wide. */
  fun lines(text: String, sp: Int, fontScale: Float, roomDp: Float): Int {
    val space = widthDp(" ", sp, fontScale)
    var lines = 1
    var used = 0f
    for (word in text.split(' ').filter { it.isNotEmpty() }) {
      val w = widthDp(word, sp, fontScale)
      if (w > roomDp) return DOES_NOT_FIT
      if (used == 0f) used = w
      else if (used + space + w <= roomDp) used += space + w
      else { lines++; used = w }
    }
    return lines
  }

  /** The estimated width of [text] on one line, dp. */
  fun widthDp(text: String, sp: Int, fontScale: Float): Float = text.sumOf { em(it) }.toFloat() * sp * fontScale

  /** A bold letter's width as a part of the font size, rounded up. */
  private fun em(c: Char): Double = when {
    c == ' ' -> 0.28
    c in "ijlI.,:;'’!|" -> 0.32
    c in "frt()-/\"" -> 0.42
    c in "mMW@%" -> 0.93
    c == 'w' -> 0.80
    c.code >= 0x2E80 -> 1.1
    c.isUpperCase() -> 0.72
    c.code >= 0x250 -> 0.75
    else -> 0.61
  }
}
