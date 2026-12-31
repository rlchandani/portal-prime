/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.text.format.DateFormat
import com.immortal.launcher.jarvis.AlarmDays
import com.immortal.launcher.jarvis.HearthpaneAlarms
import com.immortal.launcher.jarvis.HearthpaneHouseholdTools
import java.io.File
import java.util.Calendar
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

  private fun AlarmTestDevice.accept() {
    val alarms = context.getSystemService(AlarmManager::class.java)
    Mockito.doNothing().`when`(alarms).setAlarmClock(Mockito.any(AlarmManager.AlarmClockInfo::class.java), Mockito.any(PendingIntent::class.java))
  }

  /** As the screens read them, with the 12-hour clock. */
  private fun AlarmTestDevice.facts(): AlarmWords.Facts =
      Mockito.mockStatic(DateFormat::class.java).use { AlarmWords.facts(context) }

  private fun AlarmTestDevice.jarvis(vararg args: Pair<String, String>): JSONObject =
      HearthpaneAlarms(HearthpaneHouseholdTools.alarmBook(context))
          .invoke(JSONObject().apply { args.forEach { (k, v) -> put(k, v) } }.toString())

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

  @Test fun noNextRingIsNamedBesideAnAlarmThatWontRing() = AlarmTestDevice().use {
    refuse(all = true)
    start()
    var f = facts()
    assertNull(AlarmWords.next(f))
    assertNull(AlarmWords.nextMinuteOfDay(f))
    assertTrue(AlarmWords.upcoming(listOf(main, other), f, f.nowMs).all { it.nextMs == null })
    accept()
    AlarmScheduler.rescheduleMore(context)
    f = facts()
    assertTrue("the other one still rings", AlarmWords.next(f)!!.startsWith("Next: "))
    assertEquals(listOf(true, false), AlarmWords.upcoming(listOf(main, other), f, f.nowMs).map { it.nextMs == null })
  }

  @Test fun anAlarmWithoutAnExactTimeSaysItMayBeLate() = AlarmTestDevice().use {
    refuse(all = false)
    start()
    val f = facts()
    assertTrue(AlarmWords.refused(f, other)!!.startsWith("Android may ring this alarm late"))
    assertNull("it still rings", AlarmWords.wontRing(f))
    assertNull("off is off", AlarmWords.refused(f, main.copy(config = daily.copy(enabled = false))))
  }

  @Test fun anAlarmTakenAtTheNextTryIsNoLongerRefused() = AlarmTestDevice().use {
    refuse(all = true)
    start()
    assertEquals(mapOf(0 to AlarmArmed.REFUSED, 1 to AlarmArmed.REFUSED), AlarmRefusals.all.value)
    assertTrue("no next ring anywhere", AlarmScheduler.upcoming(context).all { it.nextMs == null })
    accept()
    AlarmScheduler.reschedule(context)
    assertTrue(AlarmRefusals.all.value.isEmpty())
    assertTrue(AlarmScheduler.upcoming(context).all { it.nextMs != null })
  }

  @Test fun theSwitchOnHomeSaysWhatAndroidRefused() = AlarmTestDevice().use {
    start()
    refuse(all = true)
    for (alarm in listOf(main, other)) {
      assertNull("off needs nobody", ToolsAlarmEdits.turnShown(context, alarm.copy(config = daily.copy(enabled = false))))
      assertEquals("Android refused this alarm, so it won’t ring. Turn it off and on again to try once more.",
          ToolsAlarmEdits.turnShown(context, alarm))
    }
    accept()
    for (alarm in listOf(main, other)) assertNull(ToolsAlarmEdits.turnShown(context, alarm))
  }

  /** Today picks its alarm this way too. */
  @Test fun theSoonestAlarmIsOneThatRings() = AlarmTestDevice().use {
    refuse(all = true)
    AlarmConfig.save(context, daily)
    AlarmScheduler.reschedule(context)
    assertNull(HomeAlarmSummary.soonest(AlarmScheduler.upcoming(context)))
    accept()
    MoreAlarms.edit(context) { listOf(other.copy(config = daily.copy(label = "Gym"))) }
    AlarmScheduler.rescheduleMore(context)
    assertEquals("Gym", HomeAlarmSummary.soonest(AlarmScheduler.upcoming(context))?.first?.label)
  }

  @Test fun jarvisPromisesOnlyWhatAndroidTook() = AlarmTestDevice().use {
    refuse(all = true)
    val refused = jarvis("action" to "set", "time" to "07:00")
    assertFalse(refused.toString(), refused.getBoolean("ok"))
    assertTrue(refused.toString(), "won't ring" in refused.getString("message"))
    accept()
    val set = jarvis("action" to "set", "time" to "07:00")
    assertTrue(set.toString(), "Next one:" in set.getString("message"))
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
