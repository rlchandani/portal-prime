/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The other alarms' saved list: round trip, tolerant decode, free slots. */
class MoreAlarmsTest {
  private fun alarm(id: Int, hour: Int, days: Set<Int> = emptySet(), on: Boolean = true) =
      MoreAlarms.Alarm(id, AlarmConfig.Config(on, hour, 15, "Gym", days))

  @Test fun roundTripsEveryField() {
    val list = listOf(alarm(1, 6, setOf(Calendar.MONDAY, Calendar.FRIDAY)), alarm(3, 21, on = false))
    assertEquals(list, MoreAlarms.decode(MoreAlarms.encode(list)))
  }

  @Test fun badEntriesAreDroppedNotTheWholeList() {
    val raw = """[{"id":1,"hour":6,"minute":0,"enabled":true,"days":[2,9]},{"id":0,"hour":6,"minute":0},""" +
        """{"id":2,"hour":24,"minute":0},{"id":3,"hour":5,"minute":61},"junk",{"id":1,"hour":8,"minute":0},""" +
        """{"id":4,"hour":7,"minute":30,"label":"  "}]"""
    val got = MoreAlarms.decode(raw)
    assertEquals(listOf(1, 4), got.map { it.id })
    assertEquals(setOf(2), got[0].config.days)
    assertEquals(6, got[0].config.hour)
    assertEquals("Alarm", got[1].config.label)
    assertEquals(emptyList<MoreAlarms.Alarm>(), MoreAlarms.decode("{"))
    assertEquals(emptyList<MoreAlarms.Alarm>(), MoreAlarms.decode(null))
  }

  @Test fun freeIdIsTheLowestUnusedSlotUntilFull() {
    assertEquals(1, MoreAlarms.freeId(emptyList()))
    assertEquals(2, MoreAlarms.freeId(listOf(alarm(1, 6), alarm(3, 6))))
    assertNull(MoreAlarms.freeId((1..MoreAlarms.MAX).map { alarm(it, 6) }))
  }

  @Test fun putAddsOrReplacesInIdOrder() {
    val list = MoreAlarms.put(listOf(alarm(2, 6)), alarm(1, 7))
    assertEquals(listOf(1, 2), list.map { it.id })
    assertEquals(8, MoreAlarms.put(list, alarm(2, 8)).first { it.id == 2 }.config.hour)
  }

  @Test fun everySlotHasItsOwnRequestCode() {
    val codes = (0..MoreAlarms.MAX).map(AlarmScheduler::requestCode)
    assertEquals(codes.size, codes.toSet().size)
    assertEquals(false, AlarmScheduler.SNOOZE_RC in codes)
    // Two alarms snoozed at once each keep their own snooze.
    val snoozes = (0..MoreAlarms.MAX).map(AlarmScheduler::snoozeRequestCode)
    assertEquals(snoozes.size, snoozes.toSet().size)
    assertEquals(AlarmScheduler.SNOOZE_RC, AlarmScheduler.snoozeRequestCode(MoreAlarms.MAIN_ID))
    assertEquals(emptySet<Int>(), codes.toSet() intersect snoozes.toSet())
  }
}

/** Tools › Alarm's other-alarm rows say the repeat, then a non-default label. */
class OtherAlarmSubtitleTest {
  @Test fun repeatThenLabel() {
    assertEquals("Once", otherAlarmSubtitle(AlarmConfig.Config(true, 9, 0, "Alarm", emptySet())))
    assertEquals("On weekdays · Gym", otherAlarmSubtitle(AlarmConfig.Config(true, 6, 30, "Gym",
        (Calendar.MONDAY..Calendar.FRIDAY).toSet())))
    assertEquals("Every day", otherAlarmSubtitle(AlarmConfig.Config(true, 6, 30, "", (1..7).toSet())))
  }
}

/** Tools › Alarm's Add alarm: a new, turned-on alarm in a free slot, never over a turned-off one. */
class AddOtherAlarmTest {
  private fun alarm(id: Int, on: Boolean = true) = MoreAlarms.Alarm(id, AlarmConfig.Config(on, 6, 0, "Alarm", emptySet()))

  @Test fun addTakesTheLowestFreeSlotTurnedOnWithADefaultLabel() {
    val added = MoreAlarms.add(listOf(alarm(1), alarm(2, on = false)), AlarmConfig.Config(false, 9, 15, "  ", setOf(Calendar.SATURDAY)))!!
    assertEquals(listOf(1, 2, 3), added.map { it.id })
    val c = added.last().config
    assertEquals(AlarmConfig.Config(true, 9, 15, "Alarm", setOf(Calendar.SATURDAY)), c)
    assertEquals("the turned-off alarm is kept", false, added.first { it.id == 2 }.config.enabled)
  }

  @Test fun addIsRefusedWhenEverySlotIsKept() {
    assertNull(MoreAlarms.add((1..MoreAlarms.MAX).map { alarm(it, on = false) }, AlarmConfig.Config(true, 7, 0, "Alarm", emptySet())))
  }

  @Test fun draftNeedsAValidTimeAndTrimsTheLabel() {
    val draft = OtherAlarmDraft(hour = "6", minute = "30", label = "  Gym  ").toggled(Calendar.MONDAY).toggled(Calendar.FRIDAY)
    assertEquals(AlarmConfig.Config(true, 6, 30, "Gym", setOf(Calendar.MONDAY, Calendar.FRIDAY)), draft.config())
    assertEquals(setOf(Calendar.FRIDAY), draft.toggled(Calendar.MONDAY).days)
    assertNull(OtherAlarmDraft(hour = "24").config())
    assertNull(OtherAlarmDraft(minute = "").config())
    assertEquals("Alarm", OtherAlarmDraft().config()!!.label)
  }
}

/** Tools › Alarm's Change: only the opened alarm changes, and only while it is still the one that was opened. */
class ChangeOtherAlarmTest {
  private val saturday = setOf(Calendar.SATURDAY)
  private fun config(hour: Int, on: Boolean = true) = AlarmConfig.Config(on, hour, 0, "Gym", setOf(Calendar.MONDAY))
  private fun alarm(id: Int, hour: Int, on: Boolean = true) = MoreAlarms.Alarm(id, config(hour, on))
  private val wanted = AlarmConfig.Config(true, 9, 45, "Swim", saturday)
  private fun saved(change: MoreAlarms.Change): List<MoreAlarms.Alarm> = (change as MoreAlarms.Change.Saved).alarms

  @Test fun onlyTheOpenedAlarmChangesAndKeepsItsId() {
    val before = listOf(alarm(1, 6), alarm(3, 7), alarm(4, 8, on = false))
    val after = saved(MoreAlarms.changed(before, 3, wanted, opened = config(7)))
    assertEquals(listOf(before[0], MoreAlarms.Alarm(3, wanted), before[2]), after)
    assertEquals("the given list is untouched", config(7), before[1].config)
  }

  @Test fun anAlarmRemovedMeanwhileIsNotBroughtBack() {
    val gone = MoreAlarms.Change.Gone
    assertEquals(gone, MoreAlarms.changed(listOf(alarm(1, 6)), 2, wanted, opened = config(7)))
    assertEquals(gone, MoreAlarms.changed(emptyList(), 1, wanted, opened = config(6)))
    assertEquals("the main alarm is not in this list", gone,
        MoreAlarms.changed(listOf(alarm(1, 6)), MoreAlarms.MAIN_ID, wanted, opened = config(6)))
  }

  @Test fun anAlarmThatIsNoLongerTheOpenedOneIsNotOverwritten() {
    // Jarvis moves alarms, and reuses the slot of a turned-off one: what it saved must keep ringing.
    val opened = config(7)
    for (now in listOf(opened.copy(hour = 5), opened.copy(minute = 1), opened.copy(days = saturday), opened.copy(label = "Run"))) {
      assertEquals(MoreAlarms.Change.Different, MoreAlarms.changed(listOf(MoreAlarms.Alarm(2, now)), 2, wanted, opened))
      assertEquals(MoreAlarms.Change.Different,
          MoreAlarms.changed(listOf(MoreAlarms.Alarm(2, now)), 2, wanted, opened.copy(enabled = false)))
    }
  }

  @Test fun itIsOnWhenItWasOnAtOpeningOrIsOnNow() {
    fun on(opened: Boolean, now: Boolean) = saved(MoreAlarms.changed(listOf(alarm(2, 7, on = now)), 2,
        wanted.copy(enabled = opened), opened = config(7, on = opened))).single().config.enabled
    assertEquals(true, on(opened = true, now = true))
    assertEquals("it rang once while the sheet was open", true, on(opened = true, now = false))
    assertEquals("turned on meanwhile", true, on(opened = false, now = true))
    assertEquals("off stays off", false, on(opened = false, now = false))
  }

  @Test fun savingTheSameChangeAgainIsNotAnError() {
    // The first try was saved but arming failed, or the screen turned while it saved.
    val once = saved(MoreAlarms.changed(listOf(alarm(2, 7)), 2, wanted, opened = config(7)))
    assertEquals(once, saved(MoreAlarms.changed(once, 2, wanted, opened = config(7))))
  }

  @Test fun worksWhenEverySlotIsKept() {
    val full = (1..MoreAlarms.MAX).map { alarm(it, 5 + it) }
    val after = saved(MoreAlarms.changed(full, MoreAlarms.MAX, wanted, opened = config(5 + MoreAlarms.MAX)))
    assertEquals(full.dropLast(1) + MoreAlarms.Alarm(MoreAlarms.MAX, wanted), after)
  }
}
