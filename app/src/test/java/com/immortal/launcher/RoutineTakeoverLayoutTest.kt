/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoutineTakeoverLayout as Layout
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The full-screen routine on every screen: as it always was on the Portal+, readable on the Mini both ways up. */
class RoutineTakeoverLayoutTest {
  private val scales = listOf(1f, 1.15f, 1.3f)
  private val longLabels = listOf("Toothbrushing!", "Put on my coat", "Pack lunch bag", "Backpack ready", "Handwashing it")
  private val builtIn = RoutinePictures.all.map { it.label }
  /** The cards of the emulator's pictures. */
  private val ourLabels = listOf("Get dressed", "Eat breakfast", "Brush teeth", "Two warm socks", "Water bottle",
      "Pack lunch box", "Kite backpack", "Shoes and coat")
  private val endless = "MMMMMMMMMMMMMM"
  private val shortKids = listOf("Maya", "Leo", "Nora", "Sam")
  private val longKids = listOf("Maximiliana Rose", "Bartholomew Finn", "Wilhelmina Grace", "Christopher Jay")
  private val longName = "Grandmother's afternoons"
  private val content = 800f - 2 * Layout.SIDE_DP

  /** Both Portal+ orientations and the turned Mini: (width, height) of the window in dp. */
  private val notUpright = listOf(1920 to 1219, 1280 to 1859, 1280 to 740)

  @Test fun theLongestTextsHereAreTheLongestAllowed() {
    assertEquals(RoutineCodec.NAME_MAX, longName.length)
    assertEquals(RoutineCodec.LABEL_MAX, longLabels.maxOf { it.length })
    assertEquals(RoutineCodec.KID_NAME_MAX, longKids.maxOf { it.length })
  }

  @Test fun onlyTheMiniUprightIsLaidOutAnew() {
    assertTrue(Layout.upright(LayoutClass.of(800, 1220)))
    notUpright.forEach { (w, h) -> assertFalse("$w x $h", Layout.upright(LayoutClass.of(w, h))) }
    assertFalse("a TV", Layout.upright(LayoutClass.of(540, 960, television = true)))
  }

  @Test fun theOtherScreensKeepTheirRows() {
    val rows = mapOf(1 to listOf(1), 2 to listOf(2), 3 to listOf(3), 4 to listOf(4), 5 to listOf(5),
        6 to listOf(3, 3), 7 to listOf(4, 3), 8 to listOf(4, 4), 10 to listOf(5, 5))
    for ((w, _) in notUpright) for ((n, expected) in rows) {
      val width = w - 48f
      val g = Layout.grid(upright = false, widthDp = width, heightDp = 400f, cards = n)
      val what = "$w dp, $n cards"
      assertEquals(what, expected, g.rows)
      assertEquals(what, expected.first(), g.columns)
      assertEquals(what, when (n) { 1 -> 380f; 2 -> 772f; else -> width }, g.widthDp, 0.01f)
      val sizes = listOf(g.cornerDp, g.padXDp, g.padYDp, g.gapDp, g.checkDp, g.checkPadDp, g.checkMarkSp)
      assertEquals(what, if (n > 5) listOf(28, 12, 18, 14, 72, 16, 40) else listOf(32, 6, 24, 30, 84, 22, 40), sizes)
      assertEquals(what, 250f, g.pictureMaxDp, 0f)
    }
  }

  /** A child who can't read well: the picture leads, the words are whole and the tick circle covers neither. */
  @Test fun onEveryScreenThePictureIsTheBiggestAndTheWordsAreWhole() {
    everyScreen { what, cls, scale, height, labels ->
      val g = Layout.grid(cls, if (cls == LayoutClass.COMPACT_PORTRAIT) content else widthOf(cls, height), height, labels, scale)
      val circle = g.checkPadDp + g.checkDp
      for (label in labels) {
        val type = Layout.label(g, label, scale)
        val on = "$what: '$label' at ${type.sp} sp"
        assertTrue("$on is cut", Layout.labelLines(g, label, type.sp, scale) <= type.maxLines)
        if (label != endless) assertTrue("$on is too small to read", type.sp * scale >= 28f - 0.01f)
        val words = Layout.labelHeightDp(g, label, type, scale)
        val picture = Layout.pictureDp(g, label, type, scale)
        assertTrue("$on has a picture of $picture dp over $words dp of words", picture >= maxOf(88f, 1.5f * words) - 0.1f)
        val free = g.cardHeightDp - g.padTopDp - g.padYDp - g.gapDp - picture - words
        assertTrue("$on needs ${-free} dp more", free >= -0.1f)
        val top = g.padTopDp + free / 2
        assertTrue("$on: the tick lies on the words", top + picture + g.gapDp >= circle)
        if (cls.compact) assertTrue("$on: the tick lies on the picture",
            top >= circle - 0.1f || (g.cardWidthDp - picture) / 2 >= circle - 0.1f)
      }
      val used = g.rows.size * g.cardHeightDp + (g.rows.size - 1) * Layout.GRID_GAP_DP
      assertEquals("$what: $used of $height dp", used > height + 0.1f, g.scrolls)
      if (labels.size <= RoutineCodec.MAX_CARDS) assertFalse("$what scrolls", g.scrolls)
    }
  }

  @Test fun tooManyCardsScrollInsteadOfGettingTiny() {
    val g = Layout.grid(LayoutClass.COMPACT_LANDSCAPE, 1232f, gridHeight(740, 1.3f, LayoutClass.COMPACT_LANDSCAPE),
        ourLabels + ourLabels.take(4), 1.3f)
    assertEquals(listOf(5, 5, 2), g.rows)
    assertTrue(g.scrolls)
    val low = Layout.grid(LayoutClass.COMPACT_PORTRAIT, content, 300f, ourLabels, 1f)
    assertTrue("a low window", low.scrolls)
  }

  @Test fun theShadeSaysThereIsMoreBelowAndIsGoneAtTheEnd() {
    assertEquals("at the top", 1f, Layout.moreBelow(0, 120, 24f), 0f)
    assertEquals("nearly there", 0.5f, Layout.moreBelow(108, 120, 24f), 0.001f)
    assertEquals("at the end", 0f, Layout.moreBelow(120, 120, 24f), 0f)
    assertEquals("nothing to scroll", 0f, Layout.moreBelow(0, 0, 24f), 0f)
    assertEquals("not laid out yet", 1f, Layout.moreBelow(0, Int.MAX_VALUE, 24f), 0f)
  }

  /** On the picture of the fault they were 15 dp, under the words "Get dres…". */
  @Test fun eightCardsOnTheTurnedMiniStandInLine() {
    for (scale in scales) {
      val cls = LayoutClass.COMPACT_LANDSCAPE
      val g = Layout.grid(cls, 1232f, gridHeight(740, scale, cls), ourLabels, scale)
      assertEquals(listOf(4, 4), g.rows)
      assertEquals("one size of words", 1, ourLabels.map { Layout.label(g, it, scale) }.toSet().size)
      assertEquals("one size of pictures", 1,
          ourLabels.map { Layout.pictureDp(g, it, Layout.label(g, it, scale), scale) }.toSet().size)
      assertTrue("each on one line", ourLabels.all { Layout.labelLines(g, it, Layout.label(g, it, scale).sp, scale) == 1 })
    }
  }

  @Test fun oneEndlessWordDoesNotMakeTheOthersSmall() {
    val cls = LayoutClass.COMPACT_LANDSCAPE
    val g = Layout.grid(cls, 1232f, gridHeight(740, 1f, cls), ourLabels.take(7) + endless, 1f)
    assertTrue(Layout.label(g, endless, 1f).sp < 28)
    assertTrue(Layout.label(g, "Get dressed", 1f).sp >= 34)
  }

  @Test fun thePortalPlusLooksTheSameButForTheLabelThatWasCut() {
    val height = gridHeight(1219, 1f, LayoutClass.LARGE)
    for (n in 1..8) {
      val g = Layout.grid(LayoutClass.LARGE, 1872f, height, ourLabels.take(n), 1f)
      assertEquals("$n cards", Layout.grid(false, 1872f, height, n), g)
    }
    val eight = Layout.grid(LayoutClass.LARGE, 1872f, height, ourLabels, 1f)
    for (label in ourLabels - "Two warm socks") {
      val type = Layout.label(eight, label, 1f)
      assertEquals(label, 64 to 70, type.sp to type.lineSp)
      assertEquals(label, 1, Layout.labelLines(eight, label, 64, 1f))
      assertEquals(label, 250f, Layout.pictureDp(eight, label, type, 1f), 0f)
    }
    val socks = Layout.label(eight, "Two warm socks", 1f)
    assertTrue("${socks.sp} sp", socks.sp >= 56)
    assertEquals(2, Layout.labelLines(eight, "Two warm socks", socks.sp, 1f))
    assertEquals(44, Layout.aboveCardsDp(LayoutClass.LARGE))
    assertEquals(24, Layout.belowCardsDp(LayoutClass.LARGE))
  }

  private fun widthOf(cls: LayoutClass, height: Float): Float =
      if (cls == LayoutClass.LARGE && height < 1000f) 1872f else 1232f // the upright Portal+ is as wide as the turned Mini

  /** Both Portals, both ways up, every font size, 1 to 12 cards, with every label in turn. */
  private fun everyScreen(check: (String, LayoutClass, Float, Float, List<String>) -> Unit) {
    val all = builtIn + longLabels + ourLabels + endless
    for ((w, h) in notUpright + (800 to 1220)) for (scale in scales) for (cards in 1..12) for (first in all.indices) {
      val cls = LayoutClass.of(w, h)
      val height = if (Layout.upright(cls)) gridHeight(h, scale, "School morning", shortKids.take(2), false)
          else gridHeight(h, scale, cls)
      check("$w x $h, font $scale, $cards cards", cls, scale, height, List(cards) { all[(first + it) % all.size] })
    }
  }

  /** What the one-line header, the time bar and the footer leave for the cards sideways and on the Portal+. */
  private fun gridHeight(window: Int, scale: Float, cls: LayoutClass): Float =
      window - Layout.TOP_DP - Layout.BOTTOM_DP - 96 - 24 - (38 * 1.2f * scale + 14 + 40) -
          Layout.aboveCardsDp(cls) - Layout.belowCardsDp(cls) - Layout.FOOTER_DP

  @Test fun uprightCardsStandTwoInARowAndThreeFromSevenOn() {
    val rows = (1..10).map { Layout.grid(true, content, 720f, it).rows }
    assertEquals(listOf(listOf(1), listOf(2), listOf(2, 1), listOf(2, 2), listOf(2, 2, 1), listOf(2, 2, 2),
        listOf(3, 3, 1), listOf(3, 3, 2), listOf(3, 3, 3), listOf(3, 3, 3, 1)), rows)
    for (n in 1..10) {
      val g = Layout.grid(true, content, 720f, n)
      assertTrue("$n cards are ${g.cardWidthDp} dp wide", g.cardWidthDp >= if (n <= 6) 370f else 240f)
      assertTrue("$n cards fit the width", g.columns * g.cardWidthDp + (g.columns - 1) * Layout.GRID_GAP_DP <= content + 0.01f)
      assertTrue("$n cards fit the height", g.rows.size * g.cardHeightDp + (g.rows.size - 1) * Layout.GRID_GAP_DP <= 720.01f)
    }
  }

  /** Also with four children, the longest names and the preview line, which leave the cards the least. */
  @Test fun uprightEveryLabelIsWholeUnderAPictureThatCanBeSeen() {
    everyUprightScreen { what, scale, g, labels ->
      for (label in labels) {
        val type = Layout.label(g, label, scale)
        assertTrue("$what: '$label' at ${type.sp} sp", Layout.labelLines(g, label, type.sp, scale) <= type.maxLines)
        assertTrue("$what: '$label' at ${type.sp} sp", type.sp * scale >= 28f - 0.01f)
        val words = Layout.labelHeightDp(g, label, type, scale)
        val picture = Layout.pictureDp(g, label, type, scale)
        assertTrue("$what: the picture over '$label' is $picture dp", picture >= maxOf(88f, 1.5f * words) - 0.1f)
        val used = g.padTopDp + g.padYDp + g.gapDp + picture + words
        assertTrue("$what: '$label' needs $used of ${g.cardHeightDp} dp", used <= g.cardHeightDp + 0.1f)
        val top = (g.cardHeightDp - picture - g.gapDp - words) / 2
        val circle = g.checkPadDp + g.checkDp
        assertTrue("$what: '$label' has a $picture dp picture $top dp from the top",
            (g.cardWidthDp - picture) / 2 >= circle - 0.1f || top >= circle - 0.1f)
      }
    }
  }

  @Test fun uprightOneRowKeepsTheFullPictureWhereItIsClear() {
    val tall = Layout.grid(true, content, 660f, 2)
    assertEquals(250f, Layout.pictureDp(tall, "Shoes", Layout.label(tall, "Shoes", 1f), 1f), 0f)
    val low = Layout.grid(true, content, 430f, 2)
    val type = Layout.label(low, "Brush teeth", 1.3f)
    assertEquals("beside the circle", 370f - 2 * (84 + 22), Layout.pictureDp(low, "Brush teeth", type, 1.3f), 0.01f)
    for (cards in 1..2) {
      val other = Layout.grid(false, content, 520f, cards)
      assertEquals("the other screens", 250f, Layout.pictureMaxDp(other, "Brush teeth", type, 1.3f), 0f)
    }
  }

  @Test fun theCheerFitsEveryScreenWithEveryNumberOfCards() {
    for (window in listOf(800f, 1280f, 1920f)) for (scale in scales) for (cards in 1..RoutineCodec.MAX_CARDS) {
      val cheer = Layout.cheer(cards, "All done!", window, scale)
      val what = "$window dp, font $scale, $cards cards: $cheer"
      val used = cheer.columns * cheer.pictureDp + (cheer.columns - 1) * Layout.CHEER_GAP_DP
      assertTrue(what, used <= window - 2 * Layout.SIDE_DP + 0.01f)
      assertTrue(what, cheer.pictureDp >= 120f)
      assertTrue(what, cards <= 2 * cheer.columns)
      assertTrue(what, Layout.widthDp("All done!", cheer.titleSp, scale) <= window)
      assertTrue(what, cheer.titleSp * scale >= 150f)
    }
  }

  @Test fun theCheerLooksTheSameWhereItAlreadyFitted() {
    fun full(cards: Int) = Layout.Cheer(cards, 150f, 150, 160)
    for (cards in 1..4) assertEquals(full(cards), Layout.cheer(cards, "All done!", 800f, 1f))
    for (cards in 1..7) assertEquals(full(cards), Layout.cheer(cards, "All done!", 1280f, 1.3f))
    for (cards in 1..8) assertEquals(full(cards), Layout.cheer(cards, "All done!", 1920f, 1.3f))
    assertEquals("eight stay in one row on the turned Mini", 8, Layout.cheer(8, "All done!", 1280f, 1f).columns)
    assertEquals("six stand in two rows upright", 3, Layout.cheer(6, "All done!", 800f, 1f).columns)
  }

  @Test fun uprightLabelsStayLargeAndShrinkOnlyWhenTheyMust() {
    val two = Layout.grid(true, content, gridHeight(1280, 1f, "School morning", shortKids.take(2), false), 4)
    assertEquals(64, Layout.label(two, "Brush teeth", 1f).sp)
    assertEquals(64, Layout.label(two, "Backpack", 1f).sp)
    val oneWord = Layout.label(two, "Toothbrushing!", 1f).sp
    assertTrue("one long word: $oneWord sp", oneWord in 40..62)
  }

  @Test fun uprightTheNameIsWholeBesideTheClock() {
    for (scale in scales) for (name in listOf("School morning", "Bedtime", longName)) {
      val type = Layout.name(name, content, scale)
      val room = Layout.nameWidthDp(content, scale)
      assertTrue("$name at $scale", Layout.lines(name, type.sp, scale, room) <= type.maxLines)
      assertTrue("$name at $scale is ${type.sp} sp", type.sp >= 40)
      listOf("12:45", "20:45").forEach {
        assertTrue(room + Layout.HEADER_GAP_DP + Layout.widthDp(it, Layout.CLOCK_SP, scale) <= content + 0.01f)
      }
    }
    assertEquals(54, Layout.name("School morning", content, 1.3f).sp)
  }

  @Test fun uprightTabsShowEveryChildsWholeName() {
    for (scale in scales) for (kids in listOf(shortKids, longKids)) for (n in 2..RoutineCodec.MAX_KIDS) {
      val names = kids.take(n)
      val tabs = Layout.tabs(names, content, scale)
      assertTrue(tabs.perRow * tabs.tabWidthDp + (tabs.perRow - 1) * Layout.TAB_GAP_DP <= content + 0.01f)
      names.forEach {
        assertTrue("$it of $n at $scale", Layout.widthDp(it, tabs.nameSp, scale) <= tabs.tabWidthDp - Layout.TAB_CHROME_DP)
      }
      assertTrue("$n at $scale: ${tabs.nameSp} sp", tabs.nameSp >= 20)
    }
    assertEquals("two short names stay full size", 30, Layout.tabs(shortKids.take(2), content, 1.3f).nameSp)
  }

  /** Every upright window, font size, number of children and cards, with short and with the longest names. */
  private fun everyUprightScreen(check: (String, Float, Layout.Grid, List<String>) -> Unit) {
    for (height in listOf(1220, 1280)) for (scale in scales) for (kids in 0..RoutineCodec.MAX_KIDS)
      for (long in listOf(false, true)) for (cards in 1..RoutineCodec.MAX_CARDS) {
        val name = if (long) longName else "School morning"
        val names = (if (long) longKids else shortKids).take(kids)
        val all = builtIn + longLabels + ourLabels
        val room = gridHeight(height, scale, name, names, preview = long)
        for (first in all.indices step 3) {
          val labels = List(cards) { all[(first + it) % all.size] }
          val grid = Layout.grid(LayoutClass.COMPACT_PORTRAIT, content, room, labels, scale)
          check("$height dp, font $scale, $kids children, long $long, $cards cards", scale, grid, labels)
        }
      }
  }

  /** What the header, the time bar and the footer leave for the cards; a line of plain text is 1.2 times its size. */
  private fun gridHeight(window: Int, scale: Float, name: String, kids: List<String>, preview: Boolean): Float {
    val type = Layout.name(name, content, scale)
    val nameLines = Layout.lines(name, type.sp, scale, Layout.nameWidthDp(content, scale))
    val title = nameLines * type.lineSp * scale + if (preview) 2 * 26 * 1.2f * scale else 0f
    val tabRows = if (kids.size < 2) 0 else ceil(kids.size / Layout.tabs(kids, content, scale).perRow.toFloat()).toInt()
    val tabs = when (kids.size) {
      0 -> 0
      1 -> Layout.TABS_GAP_DP + 64
      else -> Layout.TABS_GAP_DP + tabRows * Layout.TAB_HEIGHT_DP + (tabRows - 1) * Layout.TAB_GAP_DP
    }
    val timeBar = (38 + 28) * 1.2f * scale + 14 + 40
    return window - Layout.TOP_DP - Layout.BOTTOM_DP - maxOf(96f, title) - tabs - timeBar - 3 * 24 - Layout.FOOTER_DP
  }
}
