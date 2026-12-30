/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.jarvis.AlarmDays
import java.io.File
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
    for (pm in listOf(false, true)) for (text in listOf("", " ", "0", "00", "13", "19", "7a", "-1", "7 PM", "7.5")) {
      assertNull("'$text' pm=$pm", AlarmHourDraft(text, pm).hour())
    }
    for (text in listOf("", "24", "7 PM", "-1")) assertNull(text, AlarmHourDraft(text).hour())
  }

  @Test fun anInvalidHourStaysInvalidWhenTheClockSettingChanges() {
    // "13" must not turn into 13:00, nor "24" into something with AM.
    assertEquals("", AlarmHourDraft("13", pm = true).shownIn(true).text)
    assertNull(AlarmHourDraft("13", pm = true).shownIn(true).hour())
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

  @Test fun bothAlarmSheetsUseTheSharedField() {
    for (name in listOf("ApprovedToolsEveryday.kt", "ToolsOtherAlarms.kt")) {
      val source = File("src/main/java/com/immortal/launcher/$name").readText()
      assertTrue(name, "AlarmTimeFields(" in source)
      assertFalse(name, "EverydayNumberField(\"Hour\"" in source)
    }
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
    for (text in listOf("", "0", "13", "19")) {
      val draft = OtherAlarmDraft.of(alarm).on12().editHour { it.typed(text) }
      assertNull(text, draft.config())
      assertNull(text, draft.changed(alarm))
    }
  }

  @Test fun editingTheHourLeavesTheRestAlone() {
    val draft = OtherAlarmDraft("7", "5", setOf(2), "Gym")
    assertEquals(OtherAlarmDraft("7", "5", setOf(2), "Gym", pm = true), draft.editHour { it.shownIn(false).half(pm = true) })
    assertEquals(OtherAlarmDraft("7", "5", setOf(2), "Gym"), draft)
  }
}
