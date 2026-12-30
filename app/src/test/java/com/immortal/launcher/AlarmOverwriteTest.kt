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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** One failed read makes good alarm settings look empty. Nothing may then be saved over them. */
class AlarmOverwriteTest {
  private val device = AlarmTestDevice()
  private val main = MoreAlarms.MAIN_ID
  private val daily = inMinutes(180, "Work")
  private val wanted = inMinutes(300, "Alarm")
  private val first = AlarmConfig.nextTrigger(daily)!!

  private fun inMinutes(minutes: Int, label: String) = Calendar.getInstance().apply { add(Calendar.MINUTE, minutes) }.let {
    AlarmConfig.Config(true, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE), label, AlarmDays.EVERY_DAY)
  }

  /** The main alarm and alarm 1, at the same time. */
  private fun AlarmTestDevice.start(on: Boolean = true) {
    AlarmConfig.save(context, daily.copy(enabled = on))
    MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(1, daily.copy(enabled = on))) }
    AlarmScheduler.reschedule(context)
  }

  private fun AlarmTestDevice.jarvisSets(): JSONObject = HearthpaneAlarms(HearthpaneHouseholdTools.alarmBook(context))
      .invoke(JSONObject().put("action", "set").put("repeat", "every day")
          .put("time", "%02d:%02d".format(Locale.ROOT, wanted.hour, wanted.minute)).toString())

  /** The file is good, but Android read it as empty. */
  private fun AlarmTestDevice.readsEmpty(name: String) = put(name)

  @Test fun jarvisLeavesAMainAlarmThatReadsEmptyAndTakesAnotherSlot() = device.use {
    start()
    readsEmpty(AlarmConfig.PREFS)
    val reply = jarvisSets()
    assertTrue(reply.toString(), reply.getBoolean("ok"))
    assertEquals(0, prefs(AlarmConfig.PREFS).writeCount)
    assertEquals(first, alarm()!!.atMs)
    assertEquals(listOf(MoreAlarms.Alarm(1, daily), MoreAlarms.Alarm(2, wanted)), MoreAlarms.load(context))
    assertNotNull(alarm(2))
  }

  @Test fun nothingIsAddedToAListThatReadsEmpty() {
    for (on in listOf(true, false)) AlarmTestDevice().use {
      start(on)
      // The main alarm's slot is in use, so the new one would go to the list.
      AlarmConfig.save(context, daily)
      AlarmScheduler.reschedule(context)
      readsEmpty(MoreAlarms.PREFS)
      val reply = jarvisSets()
      assertFalse(reply.toString(), reply.getBoolean("ok"))
      assertTrue(reply.toString(), "can't read" in reply.getString("message"))
      assertFalse(addOtherAlarm(context, wanted))
      assertEquals(0, prefs(MoreAlarms.PREFS).writeCount)
      if (on) assertEquals(first, alarm(1)!!.atMs)
    }
  }

  @Test fun jarvisSaysSoWhenTheAlarmsCantBeOpened() {
    for (name in listOf(AlarmConfig.PREFS, MoreAlarms.PREFS)) AlarmTestDevice().use {
      start()
      val writes = listOf(AlarmConfig.PREFS, MoreAlarms.PREFS).map { prefs(it).writeCount }
      Mockito.doAnswer { call ->
        val opened = call.getArgument<String>(0)
        check(opened != name) { "can't be opened" }
        prefs(opened)
      }.`when`(context).getSharedPreferences(Mockito.anyString(), Mockito.anyInt())
      val reply = jarvisSets()
      assertFalse(reply.toString(), reply.getBoolean("ok"))
      assertEquals(writes, listOf(AlarmConfig.PREFS, MoreAlarms.PREFS).map { prefs(it).writeCount })
      for (id in 0..1) assertEquals("$name $id", first, alarm(id)!!.atMs)
    }
  }

  @Test fun onlyTurningOffIsSavedOverAMainAlarmThatReadsEmpty() {
    for (on in listOf(true, false)) AlarmTestDevice().use {
      start(on)
      readsEmpty(AlarmConfig.PREFS)
      for (save in listOf<() -> Unit>({ AlarmConfig.save(context, wanted) }, { AlarmConfig.setEnabled(context, true) },
          { AlarmConfig.setTime(context, 6, 0) }, { AlarmConfig.setDays(context, setOf(1)) }))
        assertThrows(AlarmsUnreadableException::class.java) { save() }
      assertEquals(0, prefs(AlarmConfig.PREFS).writeCount)
      AlarmConfig.setEnabled(context, false)
      AlarmConfig.setTime(context, 6, 0)
      assertEquals(6, AlarmConfig.load(context).hour)
    }
  }

  @Test fun aRefusedSaveKeepsAnUnreadableAlarmArmedThoughItsSkipIsGone() = device.use {
    AlarmSkipConfig.setEnabled(context, true)
    start()
    AlarmScheduler.skipNext(context, MoreAlarms.Alarm(main, daily), first)
    val following = alarm()!!.atMs
    readsEmpty(AlarmConfig.PREFS)
    assertThrows(AlarmsUnreadableException::class.java) { ToolsAlarmEdits.toggleDay(context, Calendar.MONDAY) }
    assertEquals(following, alarm()!!.atMs)
  }

  @Test fun aFailedSaveSaysThatOnlyARestartHelps() = device.use {
    start()
    readsEmpty(AlarmConfig.PREFS)
    val refused = assertThrows(AlarmsUnreadableException::class.java) { ToolsAlarmEdits.setTime(context, 6, 0) }
    assertEquals(ShownAlarm.CANT_CHANGE, ShownAlarm.saveError(refused))
    assertEquals(ShownAlarm.NOT_SAVED, ShownAlarm.saveError(AlarmNotSavedException()))
    SunriseConfig.save(context, SunriseConfig.unread())
    val failed = SettingsSaveState().beginEdit(0L).let { it.completeRead(it.revision, 1L, true) }
    assertTrue(failed.failed && "Try again" in ShownSunrise.of(context).note(failed))
    readsEmpty(SunriseConfig.PREFS)
    assertTrue("Restart the Portal" in ShownSunrise.of(context).note(failed))
  }

  @Test fun removingTheOtherAlarmsThatCantBeReadLetsNewOnesIn() = device.use {
    start()
    AlarmScheduler.snooze(context, 1, "Work", 9)
    readsEmpty(MoreAlarms.PREFS)
    assertFalse(addOtherAlarm(context, wanted))
    removeUnreadableAlarms(context)
    assertNull(alarm(1))
    assertNull(snooze(1))
    assertEquals("the main alarm stays", first, alarm()!!.atMs)
    assertTrue(addOtherAlarm(context, wanted))
    assertEquals(listOf(MoreAlarms.Alarm(1, wanted)), MoreAlarms.load(context))
  }

  private val corrupt = "<map>\n<int name=hour value=7 />\n</map>\n"

  /** Whole, but Android can't make sense of it: it reads as empty at every start. */
  @Test fun aCorruptFileIsReplacedOnlyAfterARestartAndACopyStays() = device.use {
    start(on = false)
    SunriseConfig.save(context, SunriseConfig.unread().copy(enabled = false))
    val names = listOf(AlarmConfig.PREFS, MoreAlarms.PREFS, SunriseConfig.PREFS)
    for (name in names) damageFile(name, corrupt)
    repeat(2) {
      assertThrows(AlarmsUnreadableException::class.java) { AlarmConfig.setEnabled(context, true) }
      assertFalse(addOtherAlarm(context, wanted))
      assertThrows(AlarmsUnreadableException::class.java) { SunriseConfig.setEnabled(context, true) }
    }
    reboot()
    AlarmScheduler.recover(context)
    AlarmConfig.setEnabled(context, true)
    assertTrue(addOtherAlarm(context, wanted))
    SunriseConfig.setEnabled(context, true)
    assertTrue(AlarmConfig.load(context).enabled && SunriseConfig.load(context).enabled)
    reboot()
    AlarmScheduler.recover(context)
    for (name in names) assertEquals(name, corrupt, UnreadableFiles.copy(context, name).readText())
  }

  @Test fun aFileThatReadsAgainAfterARestartIsStillProtectedTheNextTime() = device.use {
    start(on = false)
    readsEmpty(AlarmConfig.PREFS)
    assertThrows(AlarmsUnreadableException::class.java) { AlarmConfig.setEnabled(context, true) }
    put(AlarmConfig.PREFS, "enabled" to false, "hour" to 7)
    reboot()
    AlarmScheduler.recover(context)
    assertFalse(UnreadableFiles.copy(context, AlarmConfig.PREFS).exists())
    readsEmpty(AlarmConfig.PREFS)
    reboot()
    assertThrows(AlarmsUnreadableException::class.java) { AlarmConfig.setEnabled(context, true) }
  }

  @Test fun aCorruptFileOfArmedAlarmsIsSavedAgainFromTheLedgerAfterASecondStart() = device.use {
    start()
    for (name in listOf(AlarmConfig.PREFS, MoreAlarms.PREFS)) damageFile(name, corrupt)
    for (start in 1..2) {
      reboot()
      AlarmScheduler.recover(context)
      assertEquals("$start", start == 2, AlarmConfig.load(context) == daily)
      assertEquals("$start", start == 2, MoreAlarms.load(context) == listOf(MoreAlarms.Alarm(1, daily)))
      for (id in 0..1) assertEquals("$start $id", first, alarm(id)!!.atMs)
    }
  }

  @Test fun aNewPortalAndAFileLostForGoodTakeAlarms() {
    for (lost in listOf(false, true)) AlarmTestDevice().use {
      if (lost) {
        start(on = false)
        for (name in listOf(AlarmConfig.PREFS, MoreAlarms.PREFS)) damageFile(name)
      }
      AlarmConfig.setTime(context, wanted.hour, wanted.minute)
      AlarmConfig.setEnabled(context, true)
      assertTrue(addOtherAlarm(context, wanted))
      assertEquals(listOf(1), MoreAlarms.load(context).map { it.id })
      assertTrue(jarvisSets().getBoolean("ok"))
    }
  }
}
