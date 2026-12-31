/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Immutable

/**
 * How large text of some sp is on the glass, in dp: ask the screen's own Density ([rememberGlass]). A larger font setting
 * enlarges small text only; from 30 sp up Compose leaves it as it is, so sp times the setting is far too large.
 */
internal fun interface Glass {
  fun dp(sp: Float): Float
}

/**
 * The sizes of the full-screen picture routine (pure, so every screen is JVM-tested).
 *
 * The Portal+ (both ways up) keeps the original numbers; only a label that would be cut off changes. On the upright Mini
 * ([LayoutClass.COMPACT_PORTRAIT], 800 dp wide) the children's tabs go below the name and clock, and the cards stand two
 * in a row (three from seven cards on) instead of up to five. The turned Mini ([LayoutClass.COMPACT_LANDSCAPE]) keeps the
 * rows, with less air around them and smaller words.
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
  /** A label's letter spacing: -1.6 sp at 64 sp. */
  const val LABEL_SPACING_EM = -0.025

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
  /** The smallest words, as large as this on the glass whatever the font setting; only an endless word gets smaller. */
  const val LEAST_LABEL_DP = 28f
  private const val TINY_LABEL_SP = 12
  const val LEAST_PICTURE_DP = 88f
  /** The picture is at least this many times as high as the words under it. */
  const val BIGGEST = 1.5f
  private const val PICTURE_DP = 250f
  private const val MOST_COLUMNS = 5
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

  /** Space between the time bar and the cards, and between the cards and the footer: the turned Mini has none to spare. */
  fun aboveCardsDp(cls: LayoutClass): Int = if (cls == LayoutClass.LARGE) 44 else 24
  fun belowCardsDp(cls: LayoutClass): Int = if (cls == LayoutClass.COMPACT_LANDSCAPE) 16 else 24

  /**
   * How strongly the edge says that there is more below, 0 to 1: gone at the end, and fading out over the last [stripPx]
   * before it. The shade lies in the space under the cards ([belowCardsDp]), where scrolling cards run on, so it covers
   * nothing that could be seen without it.
   */
  fun moreBelow(scrolledPx: Int, endPx: Int, stripPx: Float): Float =
      if (stripPx <= 0f) 0f else ((endPx - scrolledPx) / stripPx).coerceIn(0f, 1f)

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
      val padTopDp: Int,
      val gapDp: Int,
      val pictureMaxDp: Float,
      val checkDp: Int,
      val checkPadDp: Int,
      val checkMarkSp: Int,
      /** One size for every label, where the cards share one. */
      val labelSp: Int? = null,
      /** The rows are higher than their share of the space. */
      val scrolls: Boolean = false,
  )

  /** The cards when every row gets the same share of the space, whatever is written on them. */
  fun grid(upright: Boolean, widthDp: Float, heightDp: Float, cards: Int): Grid {
    val columns = when {
      cards <= 1 -> 1
      !upright -> if (cards <= 5) cards else minOf(MOST_COLUMNS, (cards + 1) / 2)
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
    val pictureMax = if (upright && rows.size > 1) minOf(PICTURE_DP, cardWidth - 2 * (check + checkPad)) else PICTURE_DP
    val padY = if (low) 10 else if (small) 14 else if (dense) 18 else 24
    return Grid(upright, rows, columns, width, cardWidth, cardHeight, dense,
        cornerDp = if (dense) 28 else 32,
        padXDp = if (small) 8 else if (dense) 12 else 6,
        padYDp = padY, padTopDp = padY,
        gapDp = if (low) 6 else if (small) 10 else if (dense) 14 else 30,
        pictureMaxDp = pictureMax,
        checkDp = check, checkPadDp = checkPad, checkMarkSp = if (small) 30 else 40)
  }

  /**
   * The cards of [labels] on this screen. The picture is always clearly the biggest thing on a card, the words are whole
   * and the tick circle is on neither. Where that doesn't fit with the words at [LEAST_LABEL_DP], the rows get higher than
   * their share and the cards scroll.
   */
  fun grid(cls: LayoutClass, widthDp: Float, heightDp: Float, labels: List<String>, glass: Glass): Grid {
    val shared = grid(upright(cls), widthDp, heightDp, labels.size)
    if (cls == LayoutClass.LARGE) return highEnough(shared, labels, glass)
    // On the Mini all words have one size, so that the cards look alike and the pictures stand in line.
    if (upright(cls)) return sameForAll(highEnough(shared, labels, glass), labels, glass)
    // Turned it is low: less air and a smaller circle.
    val several = shared.rows.size > 1
    val low = shared.copy(padXDp = 12, padYDp = if (several) 10 else 14, gapDp = if (several) 6 else 10,
        checkDp = 56, checkPadDp = 10, checkMarkSp = 30)
    val circle = low.checkPadDp + low.checkDp
    val beside = low.copy(padTopDp = low.padYDp, pictureMaxDp = minOf(PICTURE_DP, low.cardWidthDp - 2 * circle))
    val below = low.copy(padTopDp = circle + 4, pictureMaxDp = minOf(PICTURE_DP, low.cardWidthDp - 2 * low.padXDp))
    return listOf(beside, below).map { sameForAll(highEnough(it, labels, glass), labels, glass) }
        .sortedWith(compareBy({ it.scrolls }, { -it.pictureMaxDp })).first()
  }

  private fun highEnough(grid: Grid, labels: List<String>, glass: Glass): Grid {
    val needed = labels.maxOfOrNull { text ->
      val words = labelHeightDp(grid, text, typeOf(leastSp(grid, text, glass)), glass)
      grid.padTopDp + grid.padYDp + grid.gapDp + words + maxOf(LEAST_PICTURE_DP, BIGGEST * words)
    } ?: 0f
    return if (grid.cardHeightDp >= needed) grid else grid.copy(cardHeightDp = needed, scrolls = true)
  }

  private fun sameForAll(grid: Grid, labels: List<String>, glass: Glass): Grid {
    if (labels.isEmpty()) return grid
    val least = leastSp(glass)
    // An endless word gets smaller alone ([label]).
    val sp = labels.filter { leastSp(grid, it, glass) == least }.minOfOrNull { label(grid, it, glass).sp } ?: least
    val same = grid.copy(labelSp = sp)
    return same.copy(pictureMaxDp = labels.minOf { pictureDp(same, it, label(same, it, glass), glass) })
  }

  /**
   * A card's label, on at most two lines. It stays 64 sp (readable from 3 m) wherever it fits, and gets smaller only until
   * no word is broken, nothing is cut off and the picture is clearly the biggest thing on the card.
   */
  fun label(grid: Grid, text: String, glass: Glass): Type {
    val least = leastSp(grid, text, glass)
    // A word that is too wide even at the usual least size gets smaller alone.
    grid.labelSp?.let { return typeOf(if (least < leastSp(glass)) least else it) }
    return typeOf((LABEL_SP downTo least).firstOrNull { fits(grid, text, typeOf(it), glass) } ?: least)
  }

  private fun fits(grid: Grid, text: String, type: Type, glass: Glass): Boolean =
      labelLines(grid, text, type.sp, glass) <= type.maxLines &&
          pictureDp(grid, text, type, glass) >=
              maxOf(LEAST_PICTURE_DP, BIGGEST * labelHeightDp(grid, text, type, glass)) - 0.01f

  private fun typeOf(sp: Int) = Type(sp, lineOf(sp), 2)

  /** [LEAST_LABEL_DP] in sp: a larger font setting doesn't make the least size larger still. */
  private fun leastSp(glass: Glass): Int =
      (TINY_LABEL_SP..LABEL_SP).firstOrNull { glass.dp(it.toFloat()) >= LEAST_LABEL_DP - 0.01f } ?: LABEL_SP

  private fun leastSp(grid: Grid, text: String, glass: Glass): Int =
      (leastSp(glass) downTo TINY_LABEL_SP).firstOrNull { labelLines(grid, text, it, glass) <= 2 } ?: TINY_LABEL_SP

  /** The picture's side once [type] has taken its lines, dp. */
  fun pictureDp(grid: Grid, text: String, type: Type, glass: Glass): Float {
    val room = grid.cardHeightDp - grid.padTopDp - grid.padYDp - grid.gapDp - labelHeightDp(grid, text, type, glass)
    return room.coerceIn(0f, pictureMaxDp(grid, text, type, glass))
  }

  /**
   * The largest picture over this label. A single upright row is high enough for the full size, but a tall label pushes
   * the picture up to the tick circle: then it stays below the circle, or gets small enough to stand beside it.
   */
  fun pictureMaxDp(grid: Grid, text: String, type: Type, glass: Glass): Float {
    if (!grid.upright || grid.rows.size > 1) return grid.pictureMaxDp
    val circle = grid.checkPadDp + grid.checkDp
    val beside = grid.cardWidthDp - 2 * circle
    // Picture and label stand in the middle of the card, so what is free above the picture is free below the label too.
    val below = grid.cardHeightDp - 2 * circle - grid.gapDp - labelHeightDp(grid, text, type, glass)
    return maxOf(beside, below).coerceIn(0f, grid.pictureMaxDp)
  }

  fun labelHeightDp(grid: Grid, text: String, type: Type, glass: Glass): Float =
      labelLines(grid, text, type.sp, glass).coerceAtMost(type.maxLines) * lineDp(type, glass)

  /** A line keeps its share of the letters' real size; Compose doesn't convert its sp on their own. */
  private fun lineDp(type: Type, glass: Glass): Float = glass.dp(type.sp.toFloat()) * type.lineSp / type.sp

  /** How many lines a label takes inside its card; [DOES_NOT_FIT] when a word would be broken. */
  fun labelLines(grid: Grid, text: String, sp: Int, glass: Glass): Int =
      wrap(text, grid.cardWidthDp - 2 * grid.padXDp, wordSpare = 1.03f) { part ->
        part.sumOf { labelEm(it) }.toFloat() * glass.dp(sp.toFloat())
      }

  /** The width kept for the clock, the same at every hour, so the name beside it never wraps anew. */
  fun clockWidthDp(glass: Glass): Float = widthDp(WIDEST_CLOCK, CLOCK_SP, glass)

  /** The width the upright name gets beside the clock. */
  fun nameWidthDp(contentDp: Float, glass: Glass): Float = contentDp - HEADER_GAP_DP - clockWidthDp(glass)

  /** The upright routine name: at most two lines, smaller only when a word or a third line wouldn't fit. */
  fun name(text: String, contentDp: Float, glass: Glass): Type {
    val width = nameWidthDp(contentDp, glass)
    val sp = (NAME_SP downTo MIN_NAME_SP step 2).firstOrNull { lines(text, it, glass, width) <= 2 } ?: MIN_NAME_SP
    return Type(sp, lineOf(sp), 2)
  }

  /** The upright tabs: as many in a row as show every name at full size, and at least two. */
  data class Tabs(val perRow: Int, val tabWidthDp: Float, val nameSp: Int)

  fun tabs(names: List<String>, contentDp: Float, glass: Glass): Tabs {
    fun tabWidth(perRow: Int) = (contentDp - TAB_GAP_DP * (perRow - 1)) / perRow
    fun fits(perRow: Int, sp: Int) = names.all { widthDp(it, sp, glass) <= tabWidth(perRow) - TAB_CHROME_DP }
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
  fun cheer(cards: Int, title: String, windowDp: Float, glass: Glass): Cheer {
    val content = windowDp - 2 * SIDE_DP
    fun side(columns: Int) = ((content - CHEER_GAP_DP * (columns - 1)) / columns).coerceIn(0f, CHEER_PICTURE_DP)
    val one = cards.coerceAtLeast(1)
    val columns = if (side(one) >= MIN_CHEER_PICTURE_DP) one else (one + 1) / 2
    // The estimate is on the wide side, so the title may use the whole window before it has to shrink.
    val sp = if (widthDp(title, CHEER_TITLE_SP, glass) <= windowDp) CHEER_TITLE_SP
        else (CHEER_TITLE_SP downTo MIN_CHEER_TITLE_SP).firstOrNull { widthDp(title, it, glass) <= content } ?: MIN_CHEER_TITLE_SP
    return Cheer(columns, side(columns), sp, (sp * 160 + CHEER_TITLE_SP - 1) / CHEER_TITLE_SP)
  }

  private fun lineOf(sp: Int) = (sp * 70 + LABEL_SP - 1) / LABEL_SP

  /** How many lines [text] takes when wrapped at its spaces; [DOES_NOT_FIT] when a single word is too wide. */
  fun lines(text: String, sp: Int, glass: Glass, roomDp: Float): Int =
      wrap(text, roomDp, wordSpare = 1f) { widthDp(it, sp, glass) }

  private fun wrap(text: String, roomDp: Float, wordSpare: Float, width: (String) -> Float): Int {
    val space = width(" ")
    var lines = 1
    var used = 0f
    for (word in text.split(' ').filter { it.isNotEmpty() }) {
      val w = width(word)
      if (w * wordSpare > roomDp) return DOES_NOT_FIT
      if (used == 0f) used = w
      else if (used + space + w <= roomDp) used += space + w
      else { lines++; used = w }
    }
    return lines
  }

  /** The estimated width of [text] on one line, dp. */
  fun widthDp(text: String, sp: Int, glass: Glass): Float = text.sumOf { em(it) }.toFloat() * glass.dp(sp.toFloat())

  /** For the small text of the Home cards, which the font setting does enlarge: a little too wide, never too narrow. */
  fun widthDp(text: String, sp: Int, fontScale: Float): Float = widthDp(text, sp, Glass { it * fontScale })
  fun lines(text: String, sp: Int, fontScale: Float, roomDp: Float): Int = lines(text, sp, Glass { it * fontScale }, roomDp)

  /**
   * The same for a card's label, closer to the real letters and with its tighter spacing ([LABEL_SPACING_EM]): the wide
   * guess would call labels too long that have always fitted. A wrong one costs a second line, for which there is room.
   */
  private fun labelEm(c: Char): Double = LABEL_SPACING_EM + when {
    c == ' ' -> 0.25
    c in "ijlI.,:;'’!|" -> 0.29
    c in "frt" -> 0.37
    c in "()-/\"" -> 0.42
    c in "mMW@%" -> 0.90
    c == 'w' -> 0.75
    c.code >= 0x2E80 -> 1.1
    c in "CDGHNOQU" -> 0.71
    c.isUpperCase() && c.code < 0x250 -> 0.65
    c.code >= 0x250 -> 0.75
    else -> 0.56
  }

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
