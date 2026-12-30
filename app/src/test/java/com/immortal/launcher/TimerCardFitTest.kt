/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.roundToInt

/** What the Timers card shows is always whole, and Custom always has its place. */
class TimerCardFitTest {
  /** "1m", "5m", "10m" and "Custom" at font 1, in a card 396 wide inside. */
  private val fixed = listOf(64, 64, 76, 116)
  private val often = listOf(174, 140, 151)

  private fun favourites(room: Int, width: Int = 396, often: List<Int> = this.often) =
      TimerCardFit.favourites(often, fixed, gap = 8, maxWidth = width, lineHeight = 64, room = room)

  @Test fun chipsWrapLikeAFlowRow() {
    assertEquals(listOf(listOf(0, 1), listOf(2, 3, 4, 5), listOf(6)), TimerCardFit.lines(often + fixed, 8, 396))
    assertEquals("exactly full", listOf(listOf(0, 1)), TimerCardFit.lines(listOf(100, 92), 8, 200))
    assertEquals("wider than the card", listOf(listOf(0), listOf(1)), TimerCardFit.lines(listOf(500, 64), 8, 396))
    assertEquals(emptyList<List<Int>>(), TimerCardFit.lines(emptyList(), 8, 396))
  }

  @Test fun onlyAsManyChipsAsLeaveCustomInSight() {
    assertEquals("three lines", 3, favourites(208))
    assertEquals("two lines", 2, favourites(207))
    assertEquals(2, favourites(136))
    assertEquals("one line is for the minutes and Custom", 0, favourites(135))
    assertEquals("not even those fit: the card scrolls as before", 0, favourites(20))
  }

  @Test fun theNarrowColumnKeepsCustomToo() {
    assertEquals(1, favourites(208, width = 262))
    assertEquals(0, favourites(207, width = 262))
  }

  @Test fun withoutChipsNothingChanges() = assertEquals(0, favourites(1_000, often = emptyList()))

  @Test fun aPausedTimerShowsItsTimeOnlyWhereTheNameKeepsItsRoom() {
    assertTrue("the standard card", TimerCardFit.showsPausedTime(396f, 1f))
    assertFalse("its larger font", TimerCardFit.showsPausedTime(396f, 1.3f))
    assertFalse("the narrow column", TimerCardFit.showsPausedTime(262f, 1f))
    assertTrue("two columns at a larger font", TimerCardFit.showsPausedTime(876f, 1.3f))
  }

  /** The standard card at font 1: 108 below the first timer, 45 for a line, 40 for "2 more timers". */
  private fun others(count: Int, room: Int) = TimerCardFit.others(count, line = 45, more = 40, room = room)

  @Test fun everyTimerThatFitsWholeIsShown() {
    assertEquals("no line about more is needed", 2, others(2, 108))
    assertEquals("exactly full", 2, others(2, 90))
    assertEquals("a taller card shows more", 9, others(9, 520))
    assertEquals(0, others(0, 0))
  }

  @Test fun noneIsCutOffAndTheRestIsCounted() {
    assertEquals("one line and \"2 more timers\"", 1, others(3, 108))
    assertEquals("one pixel short of the last", 1, others(2, 89))
    assertEquals("a line would push out the count", 0, others(2, 84))
    assertEquals("no room at all: only the count, and the card scrolls", 0, others(3, -20))
    for (count in 0..19) for (room in 0..900 step 7) {
      val shown = others(count, room)
      val used = shown * 45 + if (shown < count) 40 else 0
      assertEquals("$count timers in $room", true, used <= room || shown == 0)
    }
  }

  // --- every slot ---

  /** A card below its heading, in pixels at density 1: [scale] is the card's own density, [font] the font scale. */
  private class Slot(val name: String, cardHeight: Float, private val scale: Float, private val font: Float, val width: Int) {
    val room = cardHeight.toInt() - 2 * dp(30) - dp(32) - dp(22)

    fun dp(value: Int) = (value * scale).roundToInt()
    fun sp(value: Float) = ceil(value * scale * font).toInt()

    val chip = maxOf(dp(64), 2 * dp(17) + sp(30f))
    val running = TimerCardFit.RunningSizes(time = sp(60f), tightTime = sp(45f), nameGap = dp(8), name = sp(30f), tightName = sp(27f),
        above = dp(16), chip = chip, gap = dp(8), other = dp(12) + sp(33f), more = dp(12) + sp(28f))
    val starts = TimerCardFit.StartsSizes(ready = sp(60f), hint = sp(30f), hintGap = dp(8), above = dp(16), chip = chip, gap = dp(8))

    /** A chip whose text is [text] wide at font 1. */
    fun chipWidth(text: Int) = 2 * dp(18) + sp(text.toFloat())

    override fun toString() = "$name font $font room $room"
  }

  private fun card(halfRow: Float, rows: Int) = rows * halfRow + (rows - 1) * 12

  private val slots = listOf(1f, 1.3f).flatMap { font ->
    listOf(2, 4).flatMap { rows ->
      listOf(Slot("large", card(181f, rows), 1f, font, 396)) +
          (96..200).map { Slot("upright", card(it.toFloat(), rows), CompactWidgetGrid.COMPACT_WIDGET_SCALE, font, 318) } +
          (80..200).map { Slot("turned", card(it.toFloat(), rows), CompactWidgetGrid.COMPACT_LANDSCAPE_SCALE, font, 254) }
    }
  }

  @Test fun theSlotsStartAtTheSmallestCards() {
    assertEquals(96f, CompactWidgetGrid.MIN_HALF_ROW_PORTRAIT_DP)
    assertEquals(80f, CompactWidgetGrid.MIN_HALF_ROW_LANDSCAPE_DP)
  }

  /** What [plan] takes, added up here again. */
  private fun used(s: TimerCardFit.RunningSizes, plan: TimerCardFit.Running, others: Int): Int {
    val time = if (plan.tight) s.tightTime else s.time
    val head = if (plan.buttonBeside) maxOf(time, s.chip) else time
    val name = if (!plan.name) 0 else if (plan.tight) s.tightName else s.nameGap + s.name
    val buttons = if (plan.buttonRows == 0) 0 else s.above + plan.buttonRows * s.chip + (plan.buttonRows - 1) * s.gap
    val more = if (plan.others < others && !plan.countWithName) s.more else 0
    return head + name + buttons + plan.others * s.other + more
  }

  @Test fun inEverySlotTheRunningCardIsWhole() {
    for (slot in slots) for (timers in listOf(1, 2, 5)) for (rows in 1..2) for (ringing in listOf(false, true)) {
      val s = slot.running
      val plan = TimerCardFit.running(s, rows, ringing, timers - 1, slot.room)
      val what = "$slot, $timers timers, $rows rows, ringing $ringing: $plan"
      assertTrue(what, used(s, plan, timers - 1) <= slot.room)
      assertTrue("the name: $what", plan.name)
      assertTrue("Pause, Resume or Stop: $what", plan.buttonBeside || plan.buttonRows > 0)
      val oneRow = s.time + s.nameGap + s.name + s.above + s.chip
      if (oneRow <= slot.room) assertTrue("a whole row fits: $what", plan.buttonRows > 0)
    }
  }

  @Test fun aButtonIsNeverTooLowForAFinger() = slots.forEach { assertTrue("$it", it.chip >= 44) }

  /** The fault: 122 pixels, the buttons drawn half and nothing about the other four. */
  @Test fun theSmallCardKeepsAWholePauseAndCountsTheOthers() {
    val beside = TimerCardFit.Running(others = 0, buttonRows = 0, buttonBeside = true)
    for (ringing in listOf(false, true)) {
      val slot = Slot("upright", 220f, 0.85f, 1f, 318)
      assertEquals("ringing $ringing", beside, TimerCardFit.running(slot.running, 1, ringing, 4, 122))
      val larger = Slot("upright", 220f, 0.85f, 1.3f, 318)
      assertEquals("the count moves up beside the name, ringing $ringing", beside.copy(countWithName = true),
          TimerCardFit.running(larger.running, 1, ringing, 4, 122))
    }
  }

  /** Before the button would go, the time gets smaller. */
  @Test fun theLowestCardAtALargeFontKeepsItsButtonToo() {
    val slot = Slot("turned", 172f, 0.75f, 1.3f, 254)
    assertEquals(TimerCardFit.Running(0, 0, countWithName = true, tight = true, buttonBeside = true),
        TimerCardFit.running(slot.running, 1, false, 4, slot.room))
  }

  @Test fun whereEverythingFitsNothingChanges() {
    val slot = Slot("large", 374f, 1f, 1f, 396)
    assertEquals(TimerCardFit.Running(others = 0, buttonRows = 1), TimerCardFit.running(slot.running, 1, false, 4, 260))
    assertEquals(TimerCardFit.Running(others = 1, buttonRows = 1), TimerCardFit.running(slot.running, 1, true, 1, 260))
    assertEquals(TimerCardFit.Running(others = 4, buttonRows = 1), TimerCardFit.running(slot.running, 1, false, 4, 646))
  }

  @Test fun stopStaysEvenWhereTheNameCannot() {
    val slot = Slot("large", 374f, 1f, 1f, 396)
    val plan = TimerCardFit.running(slot.running, 1, true, 4, 70)
    assertTrue("$plan", plan.buttonBeside && !plan.name)
    assertTrue("no count line either: $plan", plan.countWithName)
    assertFalse(TimerCardFit.running(slot.running, 1, false, 4, 60).name)
  }

  private fun starts(slot: Slot, often: List<Int> = emptyList(), room: Int = slot.room) = TimerCardFit.starts(
      often, listOf(28, 28, 40).map(slot::chipWidth), slot.chipWidth(80), slot.starts, slot.width, room)

  @Test fun inEverySlotTheStartsAreWholeAndCustomIsThere() {
    for (slot in slots) for (often in listOf(emptyList(), listOf(138, 104, 115).map(slot::chipWidth))) {
      val s = slot.starts
      val plan = starts(slot, often)
      val chips = often.take(plan.favourites) + listOf(28, 28, 40).take(plan.minutes).map(slot::chipWidth) + slot.chipWidth(80)
      val rows = TimerCardFit.lines(chips, s.gap, slot.width).size
      val head = when (plan.head) {
        TimerCardFit.StartsHead.READY_AND_HINT -> s.ready + s.hintGap + s.hint + s.above
        TimerCardFit.StartsHead.READY -> s.ready + s.above
        TimerCardFit.StartsHead.HINT -> s.hint + s.above
        TimerCardFit.StartsHead.NONE -> 0
      }
      assertTrue("$slot: $plan", head + rows * s.chip + (rows - 1) * s.gap <= slot.room)
      assertTrue("a minute start too, $slot: $plan", plan.minutes > 0)
    }
  }

  @Test fun theStartsGiveUpTheirWordsBeforeTheirButtons() {
    val slot = Slot("large", 374f, 1f, 1f, 396)
    fun head(room: Int) = starts(slot, room = room).also { assertEquals("$room", 3, it.minutes) }.head
    assertEquals(TimerCardFit.StartsHead.READY_AND_HINT, head(178))
    assertEquals(TimerCardFit.StartsHead.READY, head(177))
    assertEquals(TimerCardFit.StartsHead.HINT, head(139))
    assertEquals(TimerCardFit.StartsHead.NONE, head(109))
  }

  /** The turned small Portal: four buttons need two rows there and only one is whole. */
  @Test fun aRowThatWouldBeCutLosesAMinuteNotCustom() {
    val slot = Slot("turned", 172f, 0.75f, 1f, 254)
    assertEquals(TimerCardFit.Starts(TimerCardFit.StartsHead.HINT, favourites = 0, minutes = 2), starts(slot))
  }

  @Test fun theOftenUsedOnesStillTakeThePlaceOfTheHint() {
    val slot = Slot("large", 374f, 1f, 1f, 396)
    val often = listOf(138, 104, 115).map(slot::chipWidth)
    assertEquals(TimerCardFit.Starts(TimerCardFit.StartsHead.READY_AND_HINT, 2, 3), starts(slot, often, 260))
    assertEquals(TimerCardFit.Starts(TimerCardFit.StartsHead.READY, 3, 3), starts(slot, often, 284))
  }
}
