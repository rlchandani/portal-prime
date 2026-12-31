/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.jarvis.AlarmDays
import com.immortal.launcher.jarvis.HearthpaneAlarms
import com.immortal.launcher.jarvis.HearthpaneHouseholdTools
import java.util.Calendar
import java.util.Locale
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** An alarm that can't be read but is armed: Home, Tools and Jarvis don't call it off, and can turn it off. */
class UnreadAlarmViewTest {
  private val daily = Calendar.getInstance().apply { add(Calendar.MINUTE, 180) }.let {
    AlarmConfig.Config(true, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE), "Work", AlarmDays.EVERY_DAY)
  }
  private val first = AlarmConfig.nextTrigger(daily)!!
  private val time = "%02d:%02d".format(Locale.ROOT, daily.hour, daily.minute)

  private fun AlarmTestDevice.start(others: Boolean = false) {
    AlarmConfig.save(context, daily)
    if (others) MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(1, daily)) }
    AlarmScheduler.reschedule(context)
  }

  private fun AlarmTestDevice.cantOpen(name: String) {
    Mockito.doAnswer { call ->
      val opened = call.getArgument<String>(0)
      check(opened != name) { "can't be opened" }
      prefs(opened)
    }.`when`(context).getSharedPreferences(Mockito.anyString(), Mockito.anyInt())
  }

  private fun AlarmTestDevice.jarvis(vararg args: Pair<String, Any>): JSONObject =
      HearthpaneAlarms(HearthpaneHouseholdTools.alarmBook(context))
          .invoke(JSONObject().apply { args.forEach { (k, v) -> put(k, v) } }.toString())

  @Test fun theSwitchOnHomeAndInToolsShowsItOnAtItsTimeAndTurnsItOff() {
    for (damaged in listOf(true, false)) AlarmTestDevice().use {
      start()
      if (damaged) damageFile(AlarmConfig.PREFS) else cantOpen(AlarmConfig.PREFS)
      assertEquals(ShownAlarm(daily, unread = true), ShownAlarm.of(context))
      val (now, note) = ToolsAlarmEdits.turn(context, on = false)
      assertFalse(now.config.enabled || now.unread)
      assertNull(note)
      assertNull(alarm())
    }
  }

  @Test fun theNextAlarmIsTheUnreadOne() = AlarmTestDevice().use {
    start()
    damageFile(AlarmConfig.PREFS)
    assertEquals(first, HomeAlarmSummary.soonest(AlarmScheduler.upcoming(context))?.second)
    assertTrue("an update waits", AlarmWatch.near(context, first - 60_000L, 120_000L))
  }

  @Test fun jarvisDoesNotCallItOffAndTurnsItOffByTimeOrNameOrAlone() {
    for (damaged in listOf(true, false)) for (which in listOf(null, "time" to time, "label" to "work", "all" to true))
      AlarmTestDevice().use {
        start()
        if (damaged) damageFile(AlarmConfig.PREFS) else cantOpen(AlarmConfig.PREFS)
        val told = jarvis("action" to "list")
        assertTrue(told.toString(), told.getBoolean("set") && "may still ring" in told.getString("message"))
        val reply = jarvis(*listOfNotNull("action" to "cancel", which).toTypedArray())
        assertTrue("$which $reply", reply.optString("message").startsWith("Turned off the alarm"))
        assertNull(alarm())
        assertEquals("No alarm is on.".takeIf { damaged }, jarvis("action" to "list").optString("message").takeIf { damaged })
      }
  }

  @Test fun jarvisWarnsWhenOffCouldNotBeSavedAnywhere() {
    for (saved in listOf(true, false)) for (which in listOf<Pair<String, Any>>("time" to time, "all" to true)) AlarmTestDevice().use {
      start()
      cantOpen(AlarmConfig.PREFS)
      prefs(AlarmLedgerStore.PREFS).failCommits = !saved
      val message = jarvis("action" to "cancel", which).getString("message")
      assertTrue(message, message.startsWith("Turned off the alarm"))
      assertEquals(message, !saved, "may be back after the Portal restarts" in message)
      assertNull(alarm())
    }
  }

  @Test fun jarvisSaysThatAnotherUnreadAlarmMayStillRing() = AlarmTestDevice().use {
    start(others = true)
    AlarmConfig.setEnabled(context, false)
    AlarmScheduler.reschedule(context)
    damageFile(MoreAlarms.PREFS)
    val reply = jarvis("action" to "cancel", "time" to time)
    assertFalse(reply.toString(), reply.getBoolean("ok"))
    assertTrue(reply.toString(), "may still ring" in reply.getString("message"))
    assertNotNull(alarm(1))
  }
}
