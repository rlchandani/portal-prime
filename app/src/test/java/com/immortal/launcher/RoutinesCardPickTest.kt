/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoutineFixtures.MON
import com.immortal.launcher.RoutineFixtures.at
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The card showed the three earliest routines of the day, so a fourth (bedtime) never appeared. */
class RoutinesCardPickTest {
  private fun routine(id: String, startHour: Int, startMinute: Int = 0): Routine = RoutineFixtures.bedtime().copy(
      id = id, name = id, start = startHour * 60 + startMinute, end = startHour * 60 + startMinute + 30)

  private val morning: Routine = routine("morning", 7)
  private val lunch: Routine = routine("lunch", 12, 30)
  private val homework: Routine = routine("homework", 15)
  private val tidy: Routine = routine("tidy", 17)
  private val bedtime: Routine = routine("bedtime", 19, 30)
  private val five: List<Routine> = listOf(bedtime, tidy, morning, homework, lunch)

  private fun ended(r: Routine, status: RunStatus = RunStatus.DONE, day: Int = MON): Pair<String, RoutineRun> = r.id to RoutineRun(
      r.id, day, RoutineDates.localMs(day, r.start), RoutineDates.localMs(day, r.end), status,
      RoutineDates.localMs(day, r.start + 10), if (status == RunStatus.DONE) "done" else "parent")
  private fun running(r: Routine, day: Int = MON): Pair<String, RoutineRun> = r.id to RoutineRun(
      r.id, day, RoutineDates.localMs(day, r.start), RoutineDates.localMs(day, r.end))
  private fun ids(list: List<Routine>, now: Long, vararg runs: Pair<String, RoutineRun>): List<String> =
      RoutinesCardPick.pick(list, mapOf(*runs), now).map { it.id }

  @Test fun oneRoutineShowsAtEveryHour() {
    listOf(at(MON, 6, 0), at(MON, 12, 0), at(MON, 19, 0), at(MON, 23, 59)).forEach {
      assertEquals(listOf("bedtime"), ids(listOf(bedtime), it))
    }
  }

  @Test fun threeRoutinesAllShowWithTheNextOneFirst() {
    val three = listOf(morning, homework, bedtime)
    assertEquals(listOf("morning", "homework", "bedtime"), ids(three, at(MON, 6, 0)))
    assertEquals(listOf("homework", "bedtime", "morning"), ids(three, at(MON, 12, 0), ended(morning)))
    assertEquals(listOf("bedtime", "homework", "morning"), ids(three, at(MON, 19, 0), ended(morning), ended(homework)))
    assertEquals(listOf("bedtime", "homework", "morning"),
        ids(three, at(MON, 23, 59), ended(morning), ended(homework), ended(bedtime)))
  }

  @Test fun fiveRoutinesInTheMorningShowTheFirstThree() =
      assertEquals(listOf("morning", "lunch", "homework"), ids(five, at(MON, 6, 0)))

  @Test fun fiveRoutinesAtNoonShowTheThreeStillToCome() =
      assertEquals(listOf("lunch", "homework", "tidy"), ids(five, at(MON, 12, 0), ended(morning)))

  @Test fun fiveRoutinesInTheEveningShowBedtimeFirst() =
      assertEquals(listOf("bedtime", "tidy", "homework"),
          ids(five, at(MON, 19, 0), ended(morning), ended(lunch), ended(homework), ended(tidy)))

  @Test fun fiveRoutinesAtTheEndOfTheDayKeepBedtimesResult() =
      assertEquals(listOf("bedtime", "tidy", "homework"),
          ids(five, at(MON, 23, 59), *five.map { ended(it) }.toTypedArray()))

  @Test fun afterMidnightYesterdaysRunsNoLongerCount() =
      assertEquals(listOf("morning", "lunch", "homework"),
          ids(five, at(MON + 1, 0, 0), *five.map { ended(it) }.toTypedArray()))

  @Test fun theRunningRoutineIsFirstEvenWhenStartedEarly() =
      assertEquals(listOf("bedtime", "morning", "lunch"), ids(five, at(MON, 6, 0), running(bedtime)))

  @Test fun aRoutineWaitingForACallToEndStaysFirst() =
      assertEquals("bedtime", ids(five, at(MON, 19, 45)).first())

  @Test fun closedCountsAsFinishedAndComesBeforeOtherDays() {
    val tuesday = lunch.copy(days = List(7) { it == 1 })
    assertEquals(listOf("bedtime", "morning", "lunch"),
        ids(listOf(tuesday, morning, bedtime), at(MON, 19, 0), ended(morning, RunStatus.CLOSED)))
  }

  @Test fun otherDaysAreOrderedByDateNotByHour() {
    val friday = morning.copy(days = List(7) { it == 4 })
    val tuesday = bedtime.copy(days = List(7) { it == 1 })
    assertEquals(listOf("bedtime", "morning"), ids(listOf(friday, tuesday), at(MON, 12, 0)))
  }

  @Test fun switchedOffGoesLastAlsoWhenItRanToday() {
    val off = morning.copy(enabled = false)
    assertEquals(listOf("lunch", "bedtime", "morning"), ids(listOf(off, lunch, bedtime), at(MON, 6, 0)))
    assertEquals(listOf("bedtime", "lunch", "morning"),
        ids(listOf(off, lunch, bedtime), at(MON, 19, 0), ended(off), ended(lunch)))
  }

  @Test fun skippedTodayGoesBehindOtherDays() {
    val skipped = morning.copy(skips = listOf(MON))
    val friday = lunch.copy(days = List(7) { it == 4 })
    assertEquals(listOf("lunch", "morning"), ids(listOf(skipped, friday), at(MON, 6, 0)))
  }

  @Test fun aWeeklyRoutineSkippedThisWeekGoesBehindOtherDays() {
    val skipped = morning.copy(days = List(7) { it == 2 }, skips = listOf(MON + 2))
    val sunday = lunch.copy(days = List(7) { it == 6 })
    assertEquals(listOf("lunch", "morning"), ids(listOf(skipped, sunday), at(MON, 6, 0)))
  }

  @Test fun aLaterSkipDoesNotMoveTodaysRoutine() {
    val skipsFriday = morning.copy(skips = listOf(MON + 4))
    assertEquals(listOf("morning", "bedtime"), ids(listOf(bedtime, skipsFriday), at(MON, 6, 0)))
  }

  @Test fun theOrderIsTheSameWithinAMinute() =
      assertEquals(ids(five, at(MON, 19, 29, 0)), ids(five, at(MON, 19, 29, 59)))

  // The list: 0.8 of the window, less 48 dp sheet padding and 24 dp row padding on each side.
  private fun rowIn(windowDp: Int) = windowDp * 0.8f - 2 * 48 - 2 * RoutinesListLayout.ROW_PADDING_DP

  @Test fun uprightSmallPortalPutsThePicturesOnTheirOwnLine() {
    assertEquals(RoutinesListLayout(true, 6), RoutinesListLayout.of(rowIn(800), 1f))
    assertEquals(RoutinesListLayout(true, 6, buttonBelow = true), RoutinesListLayout.of(rowIn(800), 1.3f))
  }

  /** "Start now" takes 64 dp and 130 sp, and the name is 34 sp. */
  @Test fun aLongWordOfTheNameIsNeverBrokenOnTheSmallPortal() {
    for (window in listOf(800, 1280)) for (scale in listOf(1f, 1.15f, 1.3f)) {
      val row = rowIn(window)
      val layout = RoutinesListLayout.of(row, scale)
      val pictures = if (layout.stacked) 0f else 366f + RoutinesListLayout.ROW_GAP_DP
      val button = if (layout.buttonBelow) 0f else 64 + 130 * scale + RoutinesListLayout.ROW_GAP_DP
      val word = RoutineTakeoverLayout.widthDp("Grandmother's", 34, scale)
      assertTrue("$window dp at $scale: $layout", word <= row - pictures - button)
    }
  }

  @Test fun turnedSmallPortalStaysSideBySideUntilTheTextIsLarge() {
    assertFalse(RoutinesListLayout.of(rowIn(1280), 1f).stacked)
    assertEquals("Start now stays beside the name", RoutinesListLayout(true, 6), RoutinesListLayout.of(rowIn(1280), 1.3f))
  }

  @Test fun aVeryNarrowRowShowsOnlyThePicturesThatFit() {
    assertEquals(RoutinesListLayout(true, 3, buttonBelow = true), RoutinesListLayout.of(180f, 1f))
    assertEquals(RoutinesListLayout(true, 1, buttonBelow = true), RoutinesListLayout.of(20f, 1f))
  }

  // --- The line under each name ---

  private val longTexts = listOf("Today, 7:15 PM", "Wednesday, 12:45 PM", "Wed 16 Nov, 12:45 PM", "✓ Done at 12:45 PM", "Closed at 12:45 PM")

  /** The text beside the picture, from the card's width. */
  private fun room(cardDp: Float) = cardDp - 60f - RoutinesCardText.PICTURE_DP - RoutinesCardText.GAP_DP
  private fun fit(vararg texts: String, card: Float = 322f, scale: Float = 1.3f): RoutinesCardText.Fitted =
      RoutinesCardText.fit(texts.toList(), room(card), scale)

  @Test fun onTheStandardCardTheStatusKeepsItsSizeAndWords() {
    listOf(1f, 1.3f).forEach {
      assertEquals(RoutinesCardText.Fitted(20, longTexts), RoutinesCardText.fit(longTexts, room(456f), it))
    }
  }

  @Test fun inTheNarrowColumnNoTextIsCutOffOrTiny() {
    for (roomDp in listOf(room(322f), 197f, 140f)) for (scale in listOf(1f, 1.15f, 1.3f)) {
      val fitted = RoutinesCardText.fit(longTexts + "Tomorrow, 12:45 PM", roomDp, scale)
      assertTrue("$roomDp dp at $scale: $fitted", fitted.sp >= 16)
      fitted.lines.forEach {
        assertTrue("$it, $roomDp dp at $scale", RoutineTakeoverLayout.lines(it, fitted.sp, scale, roomDp) <= 2)
        assertTrue(it, it.endsWith("PM"))
      }
    }
    assertEquals(20, fit("Today, 7:15 PM", scale = 1f).sp)
    assertEquals("24 hours need less room", 20, fit("Today, 19:15").sp)
    assertEquals("smaller before shorter", listOf("Wednesday, 12:45 PM"), fit("Wednesday, 12:45 PM", scale = 1f).lines)
  }

  @Test fun onAChildsOwnCardTheTimeIsWholeBesideTheCount() {
    val rows = longTexts.map {
      WhosThereKidDay.RoutineRow(morning, RoutineSchedule.Status(it, RoutineSchedule.Tone.NORMAL), done = 0, live = false)
    }
    for (card in listOf(322f, 456f)) for (scale in listOf(1f, 1.3f)) {
      val room = WhosThereKidDay.statusRoomDp(rows, card - 2 * 28, scale)
      val count = RoutineTakeoverLayout.widthDp(rows[0].count, WhosThereKidDay.COUNT_SP, scale)
      assertEquals(card - 2 * 28, 2 * WhosThereKidDay.ROW_PADDING_DP + room + count, 0.01f)
      val fitted = RoutinesCardText.fit(longTexts, room, scale)
      assertTrue("$card dp at $scale: $fitted", fitted.sp >= 16)
      fitted.lines.forEach { assertTrue("$it, $card dp at $scale", RoutineTakeoverLayout.lines(it, fitted.sp, scale, room) <= 2) }
    }
  }

  @Test fun largeTextShortensOnlyTheLineThatIsTooLong() {
    assertEquals(RoutinesCardText.Fitted(20, listOf("Today, 19:15", "Wed, 12:45 PM")), fit("Today, 19:15", "Wednesday, 12:45 PM"))
    assertEquals(listOf("16 Nov, 12:45 PM", "\u2713 Done 12:45 PM", "Closed 12:45 PM", "Tomorrow 7:15 AM"),
        fit("Wed 16 Nov, 12:45 PM", "\u2713 Done at 12:45 PM", "Closed at 12:45 PM", "Tomorrow, 7:15 AM").lines)
    assertEquals("the time stays whole on the second line", listOf("Tomorrow 12:45\u00A0PM"), fit("Tomorrow, 12:45 PM").lines)
  }
}
