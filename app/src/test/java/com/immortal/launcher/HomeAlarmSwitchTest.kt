/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.jarvis.AlarmDays
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The switch on Home's Alarm card turns the alarm it stands beside, and what it says is what is armed. */
class HomeAlarmSwitchTest {
  private fun daily(inMinutes: Int, label: String) = Calendar.getInstance().apply { add(Calendar.MINUTE, inMinutes) }.let {
    AlarmConfig.Config(true, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE), label, AlarmDays.EVERY_DAY)
  }

  private val main = MoreAlarms.Alarm(MoreAlarms.MAIN_ID, daily(180, "Work"))
  private val gym = MoreAlarms.Alarm(1, daily(120, "Gym"))

  private fun MoreAlarms.Alarm.turned(on: Boolean) = copy(config = config.copy(enabled = on))

  private fun AlarmTestDevice.start(mainOn: Boolean = true, other: MoreAlarms.Alarm = gym) {
    AlarmConfig.save(context, main.config.copy(enabled = mainOn))
    MoreAlarms.edit(context) { listOf(other) }
    AlarmScheduler.reschedule(context)
  }

  @Test fun theOtherAlarmGoesOffAndOnAgainAndTheMainOneStays() = AlarmTestDevice().use {
    start()
    val armedMain = alarm()
    assertNull(ToolsAlarmEdits.turnShown(context, gym.turned(false)))
    assertNull("no longer armed", alarm(1))
    assertFalse(MoreAlarms.find(context, 1)!!.config.enabled)
    assertSame("the main alarm isn't touched", armedMain, alarm())
    assertTrue(AlarmConfig.load(context).enabled)
    assertNull(ToolsAlarmEdits.turnShown(context, gym))
    assertEquals(AlarmConfig.nextTrigger(gym.config), alarm(1)?.atMs)
    assertEquals(gym, MoreAlarms.find(context, 1))
  }

  @Test fun theMainAlarmGoesOffAndTheOtherStays() = AlarmTestDevice().use {
    start()
    assertNull(ToolsAlarmEdits.turnShown(context, main.turned(false)))
    assertNull(alarm())
    assertNotNull(alarm(1))
    assertNull(ToolsAlarmEdits.turnShown(context, main))
    assertNotNull(alarm())
  }

  @Test fun theOtherAlarmGoesOffWhileTheMainOneIsOff() = AlarmTestDevice().use {
    start(mainOn = false)
    assertNull(ToolsAlarmEdits.turnShown(context, gym.turned(false)))
    assertTrue("nothing rings", armed.isEmpty())
    assertFalse("and the main alarm didn't come on", AlarmConfig.load(context).enabled)
  }

  @Test fun offStaysOffAfterARestart() = AlarmTestDevice().use {
    start()
    ToolsAlarmEdits.turnShown(context, gym.turned(false))
    reboot()
    AlarmScheduler.recover(context)
    assertNull(alarm(1))
    assertNotNull(alarm())
  }

  /** A one-time alarm is off once it rang; only its snooze is left. */
  @Test fun offEndsTheSnoozeOfThatAlarmOnly() = AlarmTestDevice().use {
    val once = gym.copy(config = gym.config.copy(enabled = false, days = emptySet()))
    start(other = once)
    AlarmScheduler.snooze(context, 1, "Gym", 9)
    AlarmScheduler.snooze(context, MoreAlarms.MAIN_ID, "Work", 9)
    assertEquals("nobody goes back to sleep on it", "Snooze ended", ToolsAlarmEdits.turnShown(context, once))
    assertNull(snooze(1))
    assertFalse(1 in ledger().snoozes)
    assertNotNull(snooze())
    assertNull("said once", ToolsAlarmEdits.turnShown(context, once))
    assertNull("on again it has no snooze", ToolsAlarmEdits.turnShown(context, once.turned(true)).also { assertNull(snooze(1)) })
    assertEquals("the main one too", "Snooze ended", ToolsAlarmEdits.turnShown(context, main.turned(false)))
    assertNull(snooze())
  }

  @Test fun aRefusedSaveSaysSoAndTheAlarmStaysArmed() = AlarmTestDevice().use {
    start()
    AlarmScheduler.snooze(context, 1, "Gym", 9)
    val before = alarm(1)
    prefs(MoreAlarms.PREFS).failCommits = true
    assertEquals(ShownAlarm.NOT_SAVED, ToolsAlarmEdits.turnShown(context, gym.turned(false)))
    assertSame(before, alarm(1))
    assertNotNull(snooze(1))
    assertEquals(gym, MoreAlarms.find(context, 1))
  }

  @Test fun anAlarmThatChangedOrWentMeanwhileIsLeftAlone() = AlarmTestDevice().use {
    start()
    val moved = gym.copy(config = daily(60, "Swim"))
    MoreAlarms.edit(context) { listOf(moved) }
    AlarmScheduler.rescheduleMore(context)
    assertEquals(changeError(MoreAlarms.Change.Different), ToolsAlarmEdits.turnShown(context, gym.turned(false)))
    assertEquals(moved, MoreAlarms.find(context, 1))
    assertNotNull(alarm(1))
    MoreAlarms.edit(context) { emptyList() }
    AlarmScheduler.rescheduleMore(context)
    assertEquals(changeError(MoreAlarms.Change.Gone), ToolsAlarmEdits.turnShown(context, gym))
    assertNull("not brought back", alarm(1))
  }

  @Test fun aListThatCantBeReadIsNotChanged() = AlarmTestDevice().use {
    start()
    assertEquals(HomeAlarmSummary.Others(listOf(gym)), HomeAlarmSummary.others(context))
    damageFile(MoreAlarms.PREFS)
    assertEquals("still shown, and on", HomeAlarmSummary.Others(listOf(gym), unread = true), HomeAlarmSummary.others(context))
    assertEquals(ShownAlarm.CANT_CHANGE, ToolsAlarmEdits.turnShown(context, gym.turned(false)))
    assertNotNull(alarm(1))
  }
}
