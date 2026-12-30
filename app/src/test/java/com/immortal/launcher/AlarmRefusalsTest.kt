/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import com.immortal.launcher.jarvis.AlarmDays
import java.io.File
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** An alarm Android doesn't take is not shown as simply on. */
class AlarmRefusalsTest {
  /** Every day, three hours from now. */
  private val daily = Calendar.getInstance().apply { add(Calendar.MINUTE, 180) }.let {
    AlarmConfig.Config(true, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE), "Work", AlarmDays.EVERY_DAY)
  }
  private val main = MoreAlarms.Alarm(MoreAlarms.MAIN_ID, daily)
  private val other = MoreAlarms.Alarm(1, daily)

  /** Without leave for exact alarms Android refuses those; [all] refuses the inexact kind too. */
  private fun AlarmTestDevice.refuse(all: Boolean) {
    val alarms = context.getSystemService(AlarmManager::class.java)
    fun refusing() = Mockito.doThrow(SecurityException("not allowed")).`when`(alarms)
    refusing().setAlarmClock(Mockito.any(AlarmManager.AlarmClockInfo::class.java), Mockito.any(PendingIntent::class.java))
    refusing().setExactAndAllowWhileIdle(Mockito.anyInt(), Mockito.anyLong(), Mockito.any(PendingIntent::class.java))
    if (all) refusing().setAndAllowWhileIdle(Mockito.anyInt(), Mockito.anyLong(), Mockito.any(PendingIntent::class.java))
  }

  private fun AlarmTestDevice.start() {
    AlarmConfig.save(context, daily)
    MoreAlarms.edit(context) { listOf(other) }
    AlarmScheduler.reschedule(context)
  }

  private fun AlarmTestDevice.facts() = AlarmWords.Facts(MoreAlarms.all(context), ledger(), System.currentTimeMillis(),
      use24 = true, refusals = AlarmRefusals.all.value)

  @Test fun anAlarmAndroidTakesSaysNothing() = AlarmTestDevice().use {
    start()
    assertTrue(AlarmRefusals.all.value.isEmpty())
    val f = facts()
    assertNull(AlarmWords.refused(f, main))
    assertNull(AlarmWords.wontRing(f))
    assertTrue(AlarmWords.refusals(f).isEmpty())
  }

  @Test fun aRefusedAlarmSaysItWontRingUntilItIsTurnedOff() = AlarmTestDevice().use {
    refuse(all = true)
    start()
    val f = facts()
    assertEquals("Android refused this alarm, so it won’t ring. Turn it off and on again to try once more.", AlarmWords.refused(f, main))
    assertEquals(2, AlarmWords.refusals(f).size)
    assertEquals(AlarmWords.wontRing(f), AlarmWords.tile(f))
    AlarmConfig.setEnabled(context, false)
    MoreAlarms.edit(context) { emptyList() }
    AlarmScheduler.reschedule(context)
    assertTrue(AlarmRefusals.all.value.isEmpty())
  }

  @Test fun anAlarmWithoutAnExactTimeSaysItMayBeLate() = AlarmTestDevice().use {
    refuse(all = false)
    start()
    val f = facts()
    assertTrue(AlarmWords.refused(f, other)!!.startsWith("Android may ring this alarm late"))
    assertNull("it still rings", AlarmWords.wontRing(f))
    assertNull("off is off", AlarmWords.refused(f, main.copy(config = daily.copy(enabled = false))))
  }

  @Test fun anAlarmTakenAtTheNextTryIsNoLongerRefused() {
    AlarmRefusals.clearForTest()
    AlarmRefusals.record(1, AlarmArmed.REFUSED)
    assertEquals(mapOf(1 to AlarmArmed.REFUSED), AlarmRefusals.all.value)
    AlarmRefusals.record(1, AlarmArmed.ON_TIME)
    assertTrue(AlarmRefusals.all.value.isEmpty())
  }

  @Test fun everyScreenWithAlarmsShowsIt() {
    fun source(name: String) = File("src/main/java/com/immortal/launcher/$name").readText()
    assertTrue("refusals = AlarmRefusals.all.value" in source("AlarmWords.kt"))
    assertTrue("AlarmWords.refusals(f)" in source("AlarmSettingsActivity.kt"))
    assertTrue("AlarmWords.refused(facts, MoreAlarms.Alarm(MoreAlarms.MAIN_ID, it))" in source("ApprovedToolsEveryday.kt"))
    assertTrue("refused = AlarmWords.refused(facts, alarm)" in source("ToolsOtherAlarms.kt"))
    assertTrue("AlarmWords.wontRing(it)" in source("HomeClockWidgets.kt"))
  }
}
