/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The routine screens need a display to run, so only their text can tell that they use the tested rules. */
class RoutineScreensWiringTest {
  private fun source(name: String, set: String = "main"): String {
    val rel = "src/$set/java/com/immortal/launcher/$name"
    return listOf(File(rel), File("app/$rel")).first { it.exists() }.readText()
  }

  /** The text of one top-level function, on one line with single spaces. */
  private fun function(source: String, name: String): String {
    val start = source.indexOf("fun $name(")
    assertTrue("$name is gone", start >= 0)
    return source.substring(start, source.indexOf("\n}", start)).replace(Regex("\\s+"), " ")
  }

  private fun assertHas(text: String, vararg parts: String) = parts.forEach { assertTrue("missing: $it", it in text) }

  @Test fun theHomeCardShowsThePickedRoutinesAndNotTheEarliestThree() {
    val card = function(source("RoutinesHomeWidget.kt"), "RoutinesHomeWidget")
    assertHas(card, "val list = remember(read, now) { RoutinesCardPick.pick(read.routines, runs, now) }",
        "list.map { r -> r to RoutineSchedule.widgetStatus(r,",
        "RoutinesCardText.fit(rows.map { statusText(it.second) },", "WidgetRow(r, status.tone, fitted.lines[i], fitted.sp)")
    assertFalse("the card sorts for itself", "sortedBy" in card || ".take(" in card)
  }

  @Test fun theChildsOwnCardFitsItsStatusLinesToo() {
    val source = source("WhosThereKidCards.kt")
    assertHas(function(source, "KidRoutines"), "WhosThereKidDay.statusRoomDp(rows, maxWidth.value, fontScale)",
        "RoutinesCardText.fit(rows.map { it.status.text }, room, fontScale)", "KidRoutineRow(row, fitted.lines[i], fitted.sp)")
    assertHas(function(source, "KidRoutineRow"), "Text(status, color =", "fontSize = statusSp.sp")
  }

  @Test fun theTakeoverAsksTheScreenAndLaysEveryPartOutUpright() {
    val source = source("RoutineTakeoverScreen.kt")
    val takeover = function(source, "RoutineTakeover")
    assertHas(takeover, "val cls = currentLayoutClass()", "val upright = RoutineTakeoverLayout.upright(cls)", "if (upright) UprightHeader(",
        "TimeBar(line, upright)", "CardGrid(r, kid, ticked, screen.lastTick, cls,",
        "RoutineTakeoverLayout.aboveCardsDp(cls).dp", "Footer(r, ticked, screen.preview, upright,",
        "if (upright) hint?.let { HintBubble(")
    assertHas(function(source, "UprightHeader"), "RoutineTakeoverLayout.name(", "RoutineTakeoverLayout.tabs(", "keys.chunked(tabs.perRow)")
    val bar = function(source, "TimeBar")
    assertHas(bar, "if (upright) {", "size.width * fraction.value")
    assertFalse("the bar glides, so the page never rests", "animate" in bar)
    assertHas(function(source, "CardGrid"), "RoutineTakeoverLayout.grid(cls, width, height, labels, glass)",
        "r.cards.chunked(grid.columns)", "val scroll = rememberCardScroll(r.id, kid)",
        "val strip = RoutineTakeoverLayout.belowCardsDp(cls).dp", "val height = (maxHeight - strip).value", ".padding(bottom = strip)",
        "RoutineTakeoverLayout.moreBelow(scroll.value, scroll.maxValue, size.height)", "if (grid.scrolls) Modifier.verticalScroll(scroll)",
        "if (grid.scrolls) Modifier.height(grid.cardHeightDp.dp)")
    assertHas(function(source, "PictureCard"), "RoutineTakeoverLayout.label(grid, c.label, glass)", "fontSize = label.sp.sp",
        "top = grid.padTopDp.dp, bottom = grid.padYDp.dp")
    assertHas(function(source, "Footer"), "if (upright) Column(", "if (!upright) hint?.let {")
  }

  @Test fun uprightTheChimeCoversTheTimeBarAndNotTheChildrensTabs() {
    val takeover = function(source("RoutineTakeoverScreen.kt"), "RoutineTakeover")
    assertHas(takeover,
        "Column { TimeBar(line, upright) } if (upright) screen.chime?.let { ChimeBubble(it, screen.quiet, Modifier) }",
        "if (!upright) screen.chime?.let { ChimeBubble(it, screen.quiet, Modifier.align(Alignment.TopCenter).padding(top = 150.dp)) }")
    assertEquals("one bubble per layout", 2, Regex("ChimeBubble\\(").findAll(takeover).count())
  }

  @Test fun theSizesComeFromTheScreensOwnConversion() {
    val source = source("RoutineTakeoverScreen.kt")
    assertHas(function(source, "rememberGlass"), "Glass { sp -> with(density) { sp.sp.toDp().value } }")
    assertFalse("sp times the font setting", "fontScale" in source)
  }

  @Test fun theDebugPicturesCloseOnlyThemselves() {
    val screen = source("RoutineTakeoverScreen.kt")
    assertHas(function(screen, "RoutineTakeover"), "Footer(r, ticked, screen.preview, upright, hint, onHoldClose, onEndPreview)")
    for (part in listOf("Footer", "HoldToClose")) {
      val text = function(screen, part)
      assertFalse("$part closes the real routine itself", "RoutineEngine" in text)
    }
    assertHas(source("RoutineTakeoverPreviewActivity.kt", set = "debug"), "onHoldClose = ::finish, onEndPreview = ::finish")
  }

  @Test fun theListShowsStartNowOnceAndWhereTheLayoutSays() {
    val row = function(source("RoutinesHomeWidget.kt"), "SheetRow")
    assertHas(row, "if (!layout.buttonBelow) SheetButton(", "if (layout.buttonBelow) Box(Modifier.align(Alignment.End)) { SheetButton(")
    assertEquals(2, Regex("SheetButton\\(").findAll(row).count())
  }

  @Test fun theCheerUsesItsMeasuredSizes() =
      assertHas(function(source("RoutineTakeoverActivity.kt"), "RoutineCheerView"),
          "RoutineTakeoverLayout.cheer(cards.size, cheer.title, maxWidth.value, rememberGlass())", "cards.chunked(layout.columns)",
          "Modifier.size(layout.pictureDp.dp)", "fontSize = layout.titleSp.sp",
          "Text(cheer.sub, color = RoutineColors.Muted, fontSize = 38.sp, textAlign = TextAlign.Center)")

  @Test fun theCardsPictureKeepsToTheSizeThatClearsTheTickCircle() =
      assertHas(function(source("RoutineTakeoverScreen.kt"), "PictureCard"),
          "RoutineTakeoverLayout.pictureMaxDp(grid, c.label, label, glass).dp", "sizeIn(maxWidth = pictureMax, maxHeight = pictureMax)")
}
