/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.jarvis.AlarmDays
import java.io.File
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Tools › Alarm "Add alarm" sheet's pure draft logic ([OtherAlarmDraft.config], [OtherAlarmDraft.toggled]) and its
 * row subtitle ([otherAlarmSubtitle]). Only a valid draft becomes a saved alarm; day toggles never mutate the draft.
 */
class OtherAlarmDraftTest {

  @Test fun validDraftBecomesAnEnabledConfig() {
    val config = OtherAlarmDraft(hour = "7", minute = "5", days = AlarmDays.WEEKDAYS, label = "Gym").config()!!
    assertTrue(config.enabled)
    assertEquals(7, config.hour)
    assertEquals(5, config.minute)
    assertEquals("Gym", config.label)
    assertEquals(AlarmDays.WEEKDAYS, config.days)
  }

  @Test fun outOfRangeOrNonNumericTimeKeepsTheDraftOpen() {
    assertNull("hour past 23 is not a clock time", OtherAlarmDraft(hour = "24", minute = "0").config())
    assertNull("minute past 59 is not a clock time", OtherAlarmDraft(hour = "7", minute = "60").config())
    assertNull("an empty field is still being typed", OtherAlarmDraft(hour = "", minute = "0").config())
    assertNull("letters are not a number", OtherAlarmDraft(hour = "7a", minute = "0").config())
    assertNull("a signed field never reaches save", OtherAlarmDraft(hour = "-1", minute = "0").config())
  }

  @Test fun midnightIsValid() {
    val config = OtherAlarmDraft(hour = "0", minute = "0").config()!!
    assertEquals(0, config.hour)
    assertEquals(0, config.minute)
  }

  @Test fun blankLabelDefaultsAndLongLabelIsCapped() {
    assertEquals("Alarm", OtherAlarmDraft(hour = "7", minute = "0", label = "   ").config()!!.label)
    val long = OtherAlarmDraft(hour = "7", minute = "0", label = "x".repeat(60)).config()!!
    assertEquals(40, long.label.length)
  }

  @Test fun togglingADayReturnsANewSetWithoutMutatingTheDraft() {
    val draft = OtherAlarmDraft(days = setOf(2))
    val added = draft.toggled(5)
    assertEquals(setOf(2, 5), added.days)
    assertEquals("original draft is unchanged", setOf(2), draft.days)
    assertEquals("toggling the same day again removes it", setOf(2), added.toggled(5).days)
  }

  @Test fun subtitleReadsRepeatThenLabelWhenItIsNotTheDefault() {
    fun subtitle(days: Set<Int>, label: String) =
        otherAlarmSubtitle(AlarmConfig.Config(enabled = true, hour = 7, minute = 0, label = label, days = days))
    assertEquals("Once", subtitle(emptySet(), "Alarm"))
    assertEquals("On weekdays", subtitle(AlarmDays.WEEKDAYS, "Alarm"))
    assertEquals("Every day", subtitle(AlarmDays.EVERY_DAY, ""))
    assertEquals("On weekdays · Gym", subtitle(AlarmDays.WEEKDAYS, "Gym"))
    assertFalse("the default label is never shown", subtitle(emptySet(), "Alarm").contains("·"))
  }

  private val long = "Take the blue bins out to the street before the lorry comes"
  private fun saved(on: Boolean = true, label: String = "Gym", days: Set<Int> = AlarmDays.WEEKDAYS) =
      AlarmConfig.Config(on, hour = 6, minute = 5, label = label, days = days)

  @Test fun aSavedAlarmOpenedAndSavedUntouchedIsTheSameAlarm() {
    for (alarm in listOf(saved(), saved(on = false), saved(days = emptySet()), saved(label = "Alarm"), saved(label = long),
        saved(label = ""))) {
      assertEquals(alarm, OtherAlarmDraft.of(alarm).changed(alarm))
    }
  }

  @Test fun theSheetIsFilledInFromTheAlarm() {
    assertEquals(OtherAlarmDraft("6", "5", AlarmDays.WEEKDAYS, "Gym"), OtherAlarmDraft.of(saved()))
    assertEquals("the default label stays an empty field, as in Add", "", OtherAlarmDraft.of(saved(label = "Alarm")).label)
    assertEquals(long.take(40), OtherAlarmDraft.of(saved(label = long)).label)
  }

  @Test fun changesReplaceTimeDaysAndLabelButNeverTurnTheAlarmOn() {
    val off = saved(on = false)
    val changed = OtherAlarmDraft.of(off).copy(hour = "23", minute = "59", days = emptySet(), label = " Swim ").changed(off)
    assertEquals(AlarmConfig.Config(false, 23, 59, "Swim", emptySet()), changed)
    assertNull("a half-typed time is not saved", OtherAlarmDraft.of(off).copy(hour = "").changed(off))
  }

  @Test fun aCutOffLongLabelIsSavedOnlyWhenEdited() {
    val alarm = saved(label = long)
    assertEquals(long, OtherAlarmDraft.of(alarm).copy(hour = "8").changed(alarm)!!.label)
    assertEquals("Bins", OtherAlarmDraft.of(alarm).copy(label = "Bins").changed(alarm)!!.label)
  }

  @Test fun clearingTheLabelGivesTheDefault() {
    assertEquals("Alarm", OtherAlarmDraft.of(saved()).copy(label = "  ").changed(saved())!!.label)
  }

  @Test fun theDraftSurvivesRotation() {
    for (draft in listOf(OtherAlarmDraft(), OtherAlarmDraft("", "7x", setOf(7, 1), "Gym, early"))) {
      assertEquals(draft, OtherAlarmDraft.ofParts(draft.parts()))
    }
    assertNull(OtherAlarmDraft.ofParts(listOf("7")))
  }
}

/** Saving a change re-arms the other alarms only, on a Portal with a fake AlarmManager. */
class ChangeOtherAlarmArmingTest {
  private val device = AlarmTestDevice()
  private val first = MoreAlarms.Alarm(1, AlarmConfig.Config(true, 6, 0, "Gym", AlarmDays.EVERY_DAY))
  private val second = MoreAlarms.Alarm(2, AlarmConfig.Config(true, 9, 0, "Swim", AlarmDays.EVERY_DAY))
  private val wanted = AlarmConfig.Config(true, 7, 30, "Gym", AlarmDays.EVERY_DAY)

  private fun AlarmTestDevice.start(vararg alarms: MoreAlarms.Alarm) {
    put(AlarmConfig.PREFS, "enabled" to true, "hour" to 5, "minute" to 0)
    MoreAlarms.edit(context) { alarms.toList() }
    AlarmScheduler.reschedule(context)
  }

  private fun clock(atMs: Long): Pair<Int, Int> = Calendar.getInstance().apply { timeInMillis = atMs }
      .let { it.get(Calendar.HOUR_OF_DAY) to it.get(Calendar.MINUTE) }

  @Test fun theNewTimeIsArmedAndTheOthersKeepTheirs() = device.use {
    start(first, second)
    val main = alarm()
    val other = alarm(2)!!.atMs
    assertTrue(saveChangedAlarm(context, first, wanted) is MoreAlarms.Change.Saved)
    assertEquals(7 to 30, clock(alarm(1)!!.atMs))
    assertEquals(clock(other), clock(alarm(2)!!.atMs))
    assertSame("the main alarm is not armed again", main, alarm())
    assertEquals(listOf(first.copy(config = wanted), second), MoreAlarms.load(context))
  }

  @Test fun anAlarmThatIsOffStaysOffAndUnarmed() = device.use {
    val off = first.copy(config = first.config.copy(enabled = false))
    start(off, second)
    assertTrue(saveChangedAlarm(context, off, wanted) is MoreAlarms.Change.Saved)
    assertNull(alarm(1))
    assertEquals(wanted.copy(enabled = false), MoreAlarms.find(context, 1)!!.config)
  }

  @Test fun aPendingSnoozeStays() = device.use {
    start(first)
    AlarmScheduler.snooze(context, 1, "Gym", 9)
    val snoozed = snooze(1)
    assertNotNull(snoozed)
    assertTrue(saveChangedAlarm(context, first, wanted) is MoreAlarms.Change.Saved)
    assertSame(snoozed, snooze(1))
    assertTrue(1 in ledger().snoozes)
  }

  @Test fun aSlotTakenByAnotherAlarmKeepsThatAlarmArmed() = device.use {
    val off = first.copy(config = first.config.copy(enabled = false))
    val jarvis = MoreAlarms.Alarm(1, AlarmConfig.Config(true, 4, 15, "Airport", emptySet()))
    start(jarvis)
    val armed = alarm(1)
    assertEquals(MoreAlarms.Change.Different, saveChangedAlarm(context, off, wanted))
    assertSame(armed, alarm(1))
    assertEquals(listOf(jarvis), MoreAlarms.load(context))
  }

  @Test fun aRemovedAlarmIsNotSavedAgain() = device.use {
    start(second)
    assertEquals(MoreAlarms.Change.Gone, saveChangedAlarm(context, first, wanted))
    assertNull(alarm(1))
    assertEquals(listOf(second), MoreAlarms.load(context))
  }

  @Test fun aOneTimeAlarmThatRangWhileItsSheetWasOpenIsOnAtTheNewTime() = device.use {
    val (opened, later) = oneTime()
    MoreAlarms.edit(context) { listOf(opened) }
    deliver(1)
    assertFalse("used up by its ring", MoreAlarms.find(context, 1)!!.config.enabled)
    assertTrue(saveChangedAlarm(context, opened, later) is MoreAlarms.Change.Saved)
    assertEquals(later, MoreAlarms.find(context, 1)!!.config)
    assertEquals(later.hour to later.minute, clock(alarm(1)!!.atMs))
  }

  /** A one-time alarm due this minute, and the same alarm two hours later. */
  private fun oneTime(): Pair<MoreAlarms.Alarm, AlarmConfig.Config> {
    val c = Calendar.getInstance()
    val due = AlarmConfig.Config(true, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), "Gym", emptySet())
    c.add(Calendar.HOUR_OF_DAY, 2)
    return MoreAlarms.Alarm(1, due) to due.copy(hour = c.get(Calendar.HOUR_OF_DAY), minute = c.get(Calendar.MINUTE))
  }
}

/** What the Change sheet says, and what it remembers when it was only hidden. */
class ChangeAlarmSheetTest {
  private val on = MoreAlarms.Alarm(1, AlarmConfig.Config(true, 7, 0, "Gym", emptySet()))
  private val off = on.copy(config = on.config.copy(enabled = false))

  @Test fun onlyAnAlarmOpenedWhileOffSaysThatItStaysOff() {
    assertEquals("This alarm is off. Saving won’t turn it on.", changeNote(off.config))
    assertNull(changeNote(on.config))
  }

  @Test fun aRefusedSaveSaysWhy() {
    assertNull(changeError(MoreAlarms.Change.Saved(listOf(on))))
    assertEquals("This alarm is gone.", changeError(MoreAlarms.Change.Gone))
    assertEquals("This alarm was changed. Check the list.", changeError(MoreAlarms.Change.Different))
  }

  @Test fun aSheetHiddenByTheRingComesBackAsOpenedWhileOn() {
    assertEquals(on, keptOpened(held = on, tapped = off))
    assertEquals(on, keptOpened(held = on, tapped = on))
    assertEquals("turned on meanwhile", on, keptOpened(held = off, tapped = on))
    assertEquals(off, keptOpened(held = off, tapped = off))
  }

  @Test fun anotherOrAMovedAlarmStartsAFreshDraft() {
    assertNull(keptOpened(held = null, tapped = on))
    assertNull(keptOpened(held = on, tapped = on.copy(id = 2)))
    assertNull(keptOpened(held = on, tapped = on.copy(config = on.config.copy(hour = 8))))
  }

  @Test fun theTimeStandsAboveTheDaysOnlyInTheNarrowColumn() {
    // Panel widths without their 32 dp edges: the turned Mini, a Portal+, the upright Mini.
    for (scale in listOf(1f, 1.15f, 1.3f)) {
      assertFalse(otherAlarmTimeBeside(386f - 64f, scale))
      assertTrue(otherAlarmTimeBeside(637f - 64f, scale))
      assertTrue(otherAlarmTimeBeside(736f - 64f, scale))
    }
  }

  @Test fun theRowShowsASkippedRingAndItsUndo() {
    val row = File("src/main/java/com/immortal/launcher/ToolsOtherAlarms.kt").readText()
        .substringAfter("internal fun OtherAlarmRow(").substringBefore("private fun OtherAlarmWords(")
    assertTrue("SkippedRing(skip, enabled = enabled, onUndo = onUndoSkip)" in row)
    assertTrue("otherAlarmTimeBeside(maxWidth.value" in row)
  }
}
