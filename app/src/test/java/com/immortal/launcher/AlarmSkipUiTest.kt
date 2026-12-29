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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** What Tools › Alarm offers and says about skipping, through the real scheduler. */
class AlarmSkipUiTest {
  private val device = AlarmTestDevice()
  private val main = MoreAlarms.MAIN_ID
  private val daily = Calendar.getInstance().apply { add(Calendar.MINUTE, 180) }.let {
    AlarmConfig.Config(true, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE), "Work", AlarmDays.EVERY_DAY)
  }
  private val alarm = MoreAlarms.Alarm(main, daily)
  private val first = AlarmConfig.nextTrigger(daily)!!

  private fun AlarmTestDevice.start() {
    AlarmSkipConfig.setEnabled(context, true)
    AlarmConfig.save(context, daily)
    AlarmScheduler.reschedule(context)
  }

  private fun facts(alarm: MoreAlarms.Alarm, on: Boolean = true, skippedMs: Long? = null) = AlarmWords.Facts(listOf(alarm),
      AlarmLedger(), first - 60_000L, true, upcoming = listOf(AlarmSkip.Upcoming(alarm, skippedMs, first)), skipOn = on)

  @Test fun onlyARepeatingAlarmThatIsOnOffersIt() {
    assertEquals(first, AlarmSkipChoice.of(facts(alarm), alarm)!!.atMs)
    assertNull("off in Settings", AlarmSkipChoice.of(facts(alarm, on = false), alarm))
    assertNull("not read yet", AlarmSkipChoice.of(null, alarm))
    val once = alarm.copy(config = daily.copy(days = emptySet()))
    assertNull(AlarmSkipChoice.of(facts(once), once))
    val off = alarm.copy(config = daily.copy(enabled = false))
    assertNull(AlarmSkipChoice.of(facts(off), off))
    assertNull("edited since it was read", AlarmSkipChoice.of(facts(alarm), alarm.copy(config = daily.copy(label = "Gym"))))
  }

  @Test fun aSkippedAlarmOffersUndoInstead() {
    val choice = AlarmSkipChoice.of(facts(alarm, skippedMs = first), alarm)!!
    assertNull(choice.atMs)
    assertNotNull(choice.skipped)
  }

  @Test fun nothingIsSaidWhenItWorked() = device.use {
    start()
    assertNull(AlarmSkipRequests.skip(context, alarm, first))
    assertNull(AlarmSkipRequests.undo(context, main))
    assertEquals(first, alarm(main)!!.atMs)
  }

  @Test fun aRefusalSaysWhy() = device.use {
    start()
    assertEquals("The alarm or its next time changed. Check it and try again.",
        AlarmSkipRequests.skip(context, alarm, first + 60_000L))
    AlarmSkipConfig.setEnabled(context, false)
    assertEquals("Skipping was turned off in Settings. The alarm rings.", AlarmSkipRequests.skip(context, alarm, first))
    assertEquals(first, alarm(main)!!.atMs)
  }

  @Test fun aDiskThatRefusesIsNeverCalledASuccess() = device.use {
    start()
    prefs(AlarmSkipStore.PREFS).failCommits = true
    assertEquals("Couldn’t skip it. The alarm still rings.", AlarmSkipRequests.skip(context, alarm, first))
    prefs(AlarmSkipStore.PREFS).failCommits = false
    assertNull(AlarmSkipRequests.skip(context, alarm, first))
    prefs(AlarmSkipStore.PREFS).failCommits = true
    assertEquals("The alarm will ring. But if the Portal restarts before then, it may be skipped again.",
        AlarmSkipRequests.undo(context, main))
    assertEquals(first, alarm(main)!!.atMs)
  }

  @Test fun anUndoWithNothingSkippedSaysItRings() = device.use {
    start()
    assertEquals("It wasn’t skipped any more. The alarm rings as usual.", AlarmSkipRequests.undo(context, main))
  }
}
