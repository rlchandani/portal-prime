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
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** An alarm the disk refused is an error, and the old alarm stays saved, shown and armed. */
class AlarmSaveFailureTest {
  private val device = AlarmTestDevice()
  private val saved = AlarmConfig.Config(true, 6, 0, "Gym", AlarmDays.EVERY_DAY)
  private val wanted = AlarmConfig.Config(false, 9, 30, "Swim", emptySet())
  private val other = MoreAlarms.Alarm(1, saved)

  private fun AlarmTestDevice.start() {
    AlarmConfig.save(context, saved)
    MoreAlarms.edit(context) { listOf(other) }
    AlarmScheduler.reschedule(context)
    prefs(AlarmConfig.PREFS).failCommits = true
    prefs(MoreAlarms.PREFS).failCommits = true
  }

  private fun refused(save: () -> Unit) {
    assertThrows(AlarmNotSavedException::class.java) { save() }
  }

  @Test fun aRefusedChangeOfAnotherAlarmLeavesItAsItWas() = device.use {
    start()
    val armed = alarm(1)
    refused { saveChangedAlarm(context, other, wanted) }
    assertEquals(listOf(other), MoreAlarms.load(context))
    assertSame(armed, alarm(1))
  }

  @Test fun aRefusedFirstAlarmLeavesTheListEmpty() = device.use {
    prefs(MoreAlarms.PREFS).failCommits = true
    refused { MoreAlarms.edit(context) { listOf(other) } }
    assertEquals(emptyList<MoreAlarms.Alarm>(), MoreAlarms.load(context))
    assertTrue(prefs(MoreAlarms.PREFS).all.isEmpty())
    assertNull(alarm(1))
  }

  @Test fun everyRefusedEditOfTheMainAlarmLeavesItAsItWas() = device.use {
    start()
    val armed = alarm()
    refused { AlarmConfig.save(context, wanted) }
    refused { ToolsAlarmEdits.setTime(context, 9, 30) }
    refused { ToolsAlarmEdits.toggleDay(context, Calendar.MONDAY) }
    refused { ToolsAlarmEdits.setEnabled(context, false) }
    assertEquals(saved, AlarmConfig.load(context))
    assertSame(armed, alarm())
  }

  @Test fun aRefusedTurnOffKeepsTheSnooze() = device.use {
    start()
    AlarmScheduler.snooze(context, MoreAlarms.MAIN_ID, "Gym", 9)
    refused { ToolsAlarmEdits.setEnabled(context, false) }
    assertNotNull(snooze())
  }

  @Test fun savingWorksAgainOnceTheDiskDoes() = device.use {
    start()
    refused { AlarmConfig.save(context, wanted) }
    prefs(AlarmConfig.PREFS).failCommits = false
    AlarmConfig.save(context, wanted)
    assertEquals(wanted, AlarmConfig.load(context))
  }

  @Test fun anAlarmRingsThoughItCantBeSwitchedOffAndStaysArmed() = device.use {
    val now = Calendar.getInstance()
    val once = AlarmConfig.Config(true, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), "Once", emptySet())
    AlarmConfig.save(context, once)
    MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(1, once)) }
    prefs(AlarmConfig.PREFS).failCommits = true
    prefs(MoreAlarms.PREFS).failCommits = true
    for (id in listOf(1, MoreAlarms.MAIN_ID)) {
      deliver(id)
      assertEquals(id, AlarmRinging.current()!!.id)
      assertNotNull("saved as on, so armed", alarm(id))
    }
    assertTrue(AlarmConfig.load(context).enabled && MoreAlarms.find(context, 1)!!.config.enabled)
  }
}
