/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.geometry.Rect
import com.immortal.launcher.jarvis.AlarmDays
import java.io.File
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hour typed for an alarm, as 0–23 or as 1–12 with AM/PM ([AlarmHourDraft]); what is saved is always 0–23. */
class AlarmHourFieldTest {
  private fun shown(hour: Int, use24: Boolean = false) = AlarmHourDraft.of(hour).shownIn(use24)

  @Test fun everyHourGoesThereAndBack() {
    for (hour in 0..23) {
      assertEquals(hour, shown(hour).hour())
      assertEquals(hour, shown(hour).shownIn(true).hour())
      assertEquals(AlarmHourDraft(hour.toString()), shown(hour, use24 = true))
    }
    assertEquals("no two hours look the same", 24, (0..23).map { shown(it) }.toSet().size)
  }

  @Test fun theFieldReadsLikeTheAlarmsOwnTime() {
    for (hour in 0..23) {
      val draft = shown(hour)
      assertEquals(AlarmWords.time(hour, 30, use24 = false), "${draft.text}:30 ${if (draft.pm == true) "PM" else "AM"}")
    }
  }

  @Test fun twelveAmIsMidnightAndTwelvePmIsNoon() {
    assertEquals(0, AlarmHourDraft("12", pm = false).hour())
    assertEquals(12, AlarmHourDraft("12", pm = true).hour())
    assertEquals(AlarmHourDraft("12", pm = false), shown(0))
    assertEquals(AlarmHourDraft("12", pm = true), shown(12))
    assertEquals(19, AlarmHourDraft("7", pm = true).hour())
  }

  @Test fun anUnfinishedOrInvalidHourIsNoTime() {
    for (pm in listOf(false, true)) for (text in listOf("", " ", "0", "00", "24", "99", "7a", "-1", "7 PM", "7.5")) {
      assertNull("'$text' pm=$pm", AlarmHourDraft(text, pm).hour())
    }
    for (text in listOf("", "24", "7 PM", "-1")) assertNull(text, AlarmHourDraft(text).hour())
  }

  @Test fun anInvalidHourStaysInvalidWhenTheClockSettingChanges() {
    // "24" must not turn into something with AM, nor "0" into midnight.
    assertEquals("", AlarmHourDraft("0", pm = true).shownIn(true).text)
    assertNull(AlarmHourDraft("24", pm = true).shownIn(true).hour())
    assertNull(AlarmHourDraft("24").shownIn(false).hour())
    assertNull(AlarmHourDraft("").shownIn(false).hour())
  }

  @Test fun tappingAmOrPmMovesTheHourByHalfADayOnly() {
    for (hour in 0..23) {
      assertEquals(hour % 12, shown(hour).half(pm = false).hour())
      assertEquals(hour % 12 + 12, shown(hour).half(pm = true).hour())
    }
    assertNull("the hour is still missing", AlarmHourDraft("", pm = false).half(pm = true).hour())
  }

  @Test fun typingKeepsAmOrPm() {
    assertEquals(AlarmHourDraft("8", pm = true), AlarmHourDraft("7", pm = true).typed("8"))
    assertEquals(AlarmHourDraft("", pm = true), AlarmHourDraft("7", pm = true).typed(""))
  }

  private fun AlarmHourDraft.type(vararg texts: String) = texts.fold(this) { draft, text -> draft.typed(text) }

  @Test fun anHourFrom13To23BesideAmAndPmIsThatHour() {
    for (pm in listOf(false, true)) for (hour in 13..23) {
      val draft = AlarmHourDraft("7", pm).type("", hour.toString().take(1), hour.toString())
      assertEquals("what was typed stays", hour.toString(), draft.text)
      assertEquals(hour, draft.hour())
      assertTrue("the chips say PM", draft.shownPm)
      assertEquals("left, it reads like every other hour", shown(hour), draft.settled())
      assertEquals(AlarmHourDraft(hour.toString()), draft.shownIn(true))
      assertEquals((hour + 1) % 24, draft.stepped(increase = true, fallback = 7).hour())
      assertEquals("AM tapped", hour - 12, draft.half(pm = false).hour())
      assertEquals("PM tapped", hour, draft.half(pm = true).hour())
    }
    for (draft in listOf(AlarmHourDraft("12", pm = false), AlarmHourDraft("", pm = true), AlarmHourDraft("24", pm = false), AlarmHourDraft("19")))
      assertEquals(draft, draft.settled())
    assertFalse(AlarmHourDraft("12", pm = false).shownPm)
  }

  @Test fun aCorrectedTypoKeepsTheHalfThatWasChosen() {
    val seven = AlarmHourDraft("7", pm = false)
    assertEquals("a 1 before the 7 on the way to 10", 10, seven.type("17", "", "1", "10").hour())
    assertEquals("22 instead of 2", 2, AlarmHourDraft("", pm = false).type("2", "22", "2").hour())
    assertEquals(AlarmHourDraft("1", pm = false), seven.type("17", "1"))
  }

  @Test fun theHourFieldTakesLateHoursWithoutAnErrorAndSettlesWhenLeft() {
    val field = File("src/main/java/com/immortal/launcher/AlarmHourField.kt").readText()
        .substringAfter("private fun AlarmHourField(").substringBefore("private fun AlarmMinuteField(")
    assertTrue("alsoTo = DAY - 1" in field)
    assertTrue("onLeft = { onEdit { it.settled() } }" in field)
    assertTrue("pm = shown.shownPm" in field)
  }

  @Test fun steppingWalksThroughTheWholeDayInBothClocks() {
    for (use24 in listOf(false, true)) for (hour in 0..23) {
      assertEquals((hour + 1) % 24, shown(hour, use24).stepped(increase = true, fallback = 7).hour())
      assertEquals((hour + 23) % 24, shown(hour, use24).stepped(increase = false, fallback = 7).hour())
    }
    assertEquals(AlarmHourDraft("12", pm = true), shown(11).stepped(increase = true, fallback = 7))
    assertEquals(AlarmHourDraft("11", pm = true), shown(0).stepped(increase = false, fallback = 7))
  }

  @Test fun steppingFromAnEmptyFieldKeepsTheChosenHalf() {
    assertEquals(20, AlarmHourDraft("", pm = true).stepped(increase = true, fallback = 7).hour())
    assertEquals(8, AlarmHourDraft("", pm = false).stepped(increase = true, fallback = 19).hour())
    assertEquals(8, AlarmHourDraft("").stepped(increase = true, fallback = 7).hour())
  }

  @Test fun hourAndMinuteStandBesideEachOtherExceptInANarrowColumn() {
    for (scale in listOf(1f, 1.15f, 1.3f)) {
      assertFalse(alarmTimeFieldsBeside(322f, scale))
      // The sheet's inside on the upright Mini and on a Portal+.
      assertTrue(alarmTimeFieldsBeside(688f, scale))
      assertTrue(alarmTimeFieldsBeside(816f, scale))
    }
  }

  /** A number field's form, from its top, at font scale 1: padding 16, title 32, gap 12, field 68, message. */
  private val fieldBottom = 128f
  /** A gap of 20 and a box with two lines of text. */
  private val messageHeight = 116f
  /** The box's own padding below its last line. */
  private val messagePadding = 16f

  /** Where the form ends up, scrolled by Compose's own rule. */
  private fun scrolled(from: Float, room: Float, views: List<Rect>, bottom: Float = fieldBottom): Float =
      views.fold(from) { at, view ->
        at + object : BringIntoViewSpec {}.calculateScrollDistance(bottom + view.top - at, view.height, room)
      }

  /** The turned Mini, typing: 159 dp between the card's top and its buttons. */
  @Test fun aWrongHourShowsWhatWasTypedAndTheWholeReason() {
    val room = 159f
    val textEnd = fieldBottom + messageHeight - messagePadding
    val typedTop = fieldBottom - 16f - 36f
    for (from in listOf(0f, 40f, 76f, 100f, 200f)) {
      val at = scrolled(from, room, fieldErrorViews(line = 36f, padding = 16f, message = messageHeight))
      assertTrue("from $from: the typed hour starts at ${typedTop - at}", typedTop >= at)
      assertTrue("from $from: the reason ends at ${textEnd - at} of $room", textEnd - at <= room)
    }
  }

  /**
   * The turned Mini at font scale 1.3, typing, with Hour and Minute side by side. Text grows with the scale, gaps and
   * padding don't. A letter counts as .6 of the text size, wider than these words are on average.
   */
  @Test fun atLargeTextTheReasonFitsOnOneLineUnderTheTypedNumber() {
    val scale = 1.3f
    val room = 277f - 2f - (24f + 24f + 32f + 32f * scale) // the card without its two lines and its buttons
    val textWidth = (816f - 24f) / 2 - 40f
    val line = 36f * scale
    val bottom = 16f + 32f * scale + 12f + line + 32f
    for ((min, max) in listOf(1 to 12, 0 to 23, 0 to 59, 1 to 31, 2000 to 2100)) {
      val reason = numberFieldReason(min, max)
      val lines = ceil(reason.length * .6f * 22f * scale / textWidth)
      assertEquals(reason, 1f, lines)
      val message = 20f + 16f + lines * 32f * scale + 16f
      for (from in listOf(0f, 80f, 200f)) {
        val at = scrolled(from, room, fieldErrorViews(line, 16f, message), bottom)
        assertTrue("$reason from $from: what was typed", bottom - 16f - line >= at - .01f)
        assertTrue("$reason from $from: the reason", bottom + message - messagePadding - at <= room)
      }
    }
  }

  /** Closed with Done, the keyboard makes the sheet small again when the same wrong number is tapped. */
  @Test fun theReasonIsShownAgainWhenTypingStartsInTheWrongField() {
    val error = mutableStateOf("Use 1 to 12.")
    val typing = mutableStateOf(true)
    var times = 0
    HomeComposition().run({ FieldErrorShown(error.value, typing.value) { times++ } }) { settle ->
      settle()
      assertEquals("a new reason", 1, times)
      typing.value = false
      settle()
      assertEquals("the keyboard closed, or another field is typed in", 1, times)
      typing.value = true
      settle()
      assertEquals("back in the field", 2, times)
      typing.value = false
      settle()
      error.value = "Couldn’t start the timer. Try again."
      settle()
      assertEquals("another reason, also when nothing is typed", 3, times)
    }
  }

  @Test fun theReasonNamesTheRange() {
    assertEquals("Use 1 to 12.", numberFieldReason(1, 12))
    assertEquals("Use 0 to 23.", numberFieldReason(0, 23))
  }

  @Test fun withTooLittleRoomTheTypedHourStays() {
    for (from in listOf(0f, 76f, 200f)) {
      val at = scrolled(from, 120f, fieldErrorViews(36f, 16f, messageHeight))
      assertEquals("from $from", fieldBottom - 16f - 36f, at)
    }
  }

  @Test fun withRoomForEverythingNothingMoves() {
    assertEquals(0f, scrolled(0f, 400f, fieldErrorViews(36f, 16f, messageHeight)))
  }

  /** Every number field: the alarms' hour and minute, a countdown's month, day and year. */
  @Test fun theReasonIsRightUnderTheField() {
    val field = File("src/main/java/com/immortal/launcher/ApprovedToolsEveryday.kt").readText()
        .substringAfter("internal fun EverydayNumberField(").substringBefore("\n}\n")
    assertTrue("EverydayFieldError(error, typing)" in field.substringAfter("ToolsField(title").substringBefore("Spacer("))
  }

  @Test fun bothAlarmSheetsUseTheSharedField() {
    for (name in listOf("ApprovedToolsEveryday.kt", "ToolsOtherAlarms.kt")) {
      val source = File("src/main/java/com/immortal/launcher/$name").readText()
      assertTrue(name, "AlarmTimeFields(" in source)
      assertFalse(name, "EverydayNumberField(\"Hour\"" in source)
    }
  }
}

/** The main alarm's Change time sheet, from opening to Save, Cancel or rotation. */
class AlarmTimeDraftTest {
  private fun saved(hour: Int) = AlarmConfig.Config(true, hour, 5, "Alarm", AlarmDays.WEEKDAYS)
  private val scope = object : SaverScope { override fun canBeSaved(value: Any) = value is String || value is List<*> }
  private fun rotated(draft: AlarmTimeDraft?): AlarmTimeDraft? =
      with(AlarmTimeDraftSaver) { scope.save(draft) }?.let { AlarmTimeDraftSaver.restore(it) }
  private fun AlarmTimeDraft.tap(pm: Boolean) = editHour { it.shownIn(false).half(pm) }

  @Test fun openedUntouchedItIsTheSavedTime() {
    for (hour in 0..23) {
      val draft = AlarmTimeDraft.opened(null, saved(hour))
      assertEquals(hour, draft.hour.hour())
      assertEquals(5, draft.minuteOfHour())
    }
  }

  @Test fun theChipsMoveTheHourThatIsSaved() {
    val draft = AlarmTimeDraft.opened(null, saved(7))
    assertEquals(19, draft.tap(pm = true).hour.hour())
    assertEquals(7, draft.tap(pm = true).tap(pm = false).hour.hour())
    assertEquals("the minute stays", "5", draft.tap(pm = true).minute)
    assertEquals(0, AlarmTimeDraft.opened(null, saved(12)).tap(pm = false).hour.hour())
  }

  @Test fun afterCancelTheSheetOpensWithTheSavedHourAndNoLeftoverHalf() {
    val typed = AlarmTimeDraft.opened(null, saved(7)).tap(pm = true)
    assertEquals("only hidden: kept", typed, AlarmTimeDraft.opened(typed, saved(7)))
    val reopened = AlarmTimeDraft.opened(null, saved(7))
    assertEquals(AlarmTimeDraft(AlarmHourDraft("7"), "5"), reopened)
    assertEquals(AlarmHourDraft("7", pm = false), reopened.hour.shownIn(false))
  }

  @Test fun rotationKeepsTheHourItsHalfAndTheMinute() {
    for (pm in listOf(null, false, true)) for (text in listOf("7", "12", "", "13")) {
      val draft = AlarmTimeDraft(AlarmHourDraft(text, pm), "5x")
      assertEquals(draft, rotated(draft))
    }
    assertNull("no draft comes back as none", rotated(null))
    assertNull(AlarmTimeDraft.ofParts(listOf("7", "5")))
  }

  @Test fun theSheetHoldsOneDraftAndForgetsItOnCancelAndSave() {
    val sheet = File("src/main/java/com/immortal/launcher/ApprovedToolsEveryday.kt").readText()
        .substringAfter("internal fun ToolsAlarmContent(").substringBefore("internal fun ToolsCountdownsContent(")
    assertTrue("timeDraft = AlarmTimeDraft.opened(timeDraft, alarm)" in sheet)
    assertTrue("timeDraft = timeDraft?.editHour(edit)" in sheet)
    assertEquals("Cancel and Save", 2, sheet.split("timeDraft = null").size - 1)
  }

  @Test fun amAndPmAreAnnouncedAsRadioButtons() {
    val chips = File("src/main/java/com/immortal/launcher/AlarmHourField.kt").readText()
        .substringAfter("private fun HalfDayChips(")
    assertTrue("role = Role.RadioButton" in chips)
    assertTrue("selected = chosen" in chips)
  }
}

/** The Add and Change alarm sheets' draft with AM/PM. */
class OtherAlarmDraftHalfDayTest {
  private fun saved(hour: Int) = AlarmConfig.Config(true, hour, 30, "Gym", AlarmDays.WEEKDAYS)
  private fun OtherAlarmDraft.on12() = editHour { it.shownIn(false) }

  @Test fun openedAndSavedUntouchedNoAlarmMoves() {
    for (hour in 0..23) {
      val alarm = saved(hour)
      val draft = OtherAlarmDraft.of(alarm)
      assertEquals(alarm, draft.changed(alarm))
      assertEquals(alarm, draft.on12().changed(alarm))
      assertEquals("there and back", alarm, draft.editHour { it.shownIn(false).half(hour < 12).half(hour >= 12) }.changed(alarm))
    }
  }

  @Test fun rotationKeepsTheHourAndItsHalf() {
    for (hour in 0..23) {
      val draft = OtherAlarmDraft.of(saved(hour)).on12()
      assertEquals(draft, OtherAlarmDraft.ofParts(draft.parts()))
    }
    val unfinished = OtherAlarmDraft("", "7x", setOf(7, 1), "PM", pm = false)
    assertEquals(unfinished, OtherAlarmDraft.ofParts(unfinished.parts()))
    val label = OtherAlarmDraft("7", "0", emptySet(), "PM")
    assertEquals("a label is never read as the half", label, OtherAlarmDraft.ofParts(label.parts()))
  }

  @Test fun aDraftSavedByAnEarlierVersionIsStill24Hour() {
    assertEquals(19, OtherAlarmDraft.ofParts(listOf("19", "30", "Gym", "2"))!!.config()!!.hour)
  }

  @Test fun anHourThatIsNotOnTheClockIsNotSaved() {
    val alarm = saved(19)
    for (text in listOf("", "0", "24", "99")) {
      val draft = OtherAlarmDraft.of(alarm).on12().editHour { it.typed(text) }
      assertNull(text, draft.config())
      assertNull(text, draft.changed(alarm))
    }
  }

  @Test fun nineteenTypedOnATwelveHourClockIsSavedAsSevenInTheEvening() {
    val draft = OtherAlarmDraft.of(saved(7)).on12().editHour { it.typed("1") }.editHour { it.typed("19") }
    assertEquals("Save while the field is still in use", saved(19), draft.changed(saved(7)))
    assertEquals(draft, OtherAlarmDraft.ofParts(draft.parts()))
  }

  @Test fun editingTheHourLeavesTheRestAlone() {
    val draft = OtherAlarmDraft("7", "5", setOf(2), "Gym")
    assertEquals(OtherAlarmDraft("7", "5", setOf(2), "Gym", pm = true), draft.editHour { it.shownIn(false).half(pm = true) })
    assertEquals(OtherAlarmDraft("7", "5", setOf(2), "Gym"), draft)
  }
}
