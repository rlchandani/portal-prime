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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/**
 * Damaged alarm settings are saved again from the ledger at the next app start. One that was really turned off or
 * removed never comes back, and what can't be repaired rings as before ([AlarmUnreadableTest]).
 */
class AlarmRepairTest {
  private val device = AlarmTestDevice()
  private val main = MoreAlarms.MAIN_ID

  /** Every day, three hours from now. */
  private val daily = inMinutes(180, "Work", AlarmDays.EVERY_DAY)
  private val once = inMinutes(120, "Nap", emptySet())
  private val first = AlarmConfig.nextTrigger(daily)!!
  private val others = listOf(MoreAlarms.Alarm(1, daily), MoreAlarms.Alarm(2, once))

  private fun inMinutes(minutes: Int, label: String, days: Set<Int>): AlarmConfig.Config =
      Calendar.getInstance().apply { add(Calendar.MINUTE, minutes) }.let {
        AlarmConfig.Config(true, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE), label, days)
      }

  private fun AlarmTestDevice.start(mainAlarm: AlarmConfig.Config = daily) {
    AlarmConfig.save(context, mainAlarm)
    MoreAlarms.edit(context) { others }
    AlarmScheduler.reschedule(context)
  }

  /** Android gives an empty file for a damaged one. [list] is what is left of the others' list. */
  private fun AlarmTestDevice.damage(list: String? = null) {
    put(AlarmConfig.PREFS)
    if (list == null) put(MoreAlarms.PREFS) else put(MoreAlarms.PREFS, "alarms" to list)
  }

  private fun AlarmTestDevice.restart() {
    reboot()
    AlarmScheduler.recover(context)
  }

  private fun AlarmTestDevice.writes() = listOf(AlarmConfig.PREFS, MoreAlarms.PREFS).map { prefs(it).writeCount }

  /** The ledger as it is after [config] was armed for [due] and the Portal then went off. */
  private fun AlarmTestDevice.wasArmed(id: Int, config: AlarmConfig.Config, due: Long) {
    AlarmLedgerStore.edit(context) {
      it.armedFor(id, config.label, AlarmLedger.spec(config), due, AlarmLedger.Moment(due - 1, 5L, boot))
    }
  }

  // ----- what comes back

  @Test fun damagedAlarmsAreSavedAgainAndShown() {
    for (list in listOf(null, "", "not json")) for (mainAlarm in listOf(daily, once)) AlarmTestDevice().use {
      start(mainAlarm); damage(list); restart()
      assertEquals(mainAlarm, AlarmConfig.load(context))
      assertEquals(others, MoreAlarms.load(context))
      assertEquals(AlarmConfig.nextTrigger(mainAlarm), alarm()!!.atMs)
      assertEquals(first, alarm(1)!!.atMs)
      assertEquals(AlarmConfig.nextTrigger(once), alarm(2)!!.atMs)
      assertTrue(ledger().missed.isEmpty())
    }
  }

  @Test fun onlyTheDamagedFileIsWritten() = device.use {
    start()
    put(AlarmConfig.PREFS)
    val before = writes()
    restart()
    assertEquals(daily, AlarmConfig.load(context))
    assertEquals(before[1], writes()[1])
  }

  @Test fun aRepeatingAlarmKeepsRepeatingAfterItsRing() {
    for (id in listOf(main, 1)) AlarmTestDevice().use {
      val due = System.currentTimeMillis() - 3 * 60_000L
      val late = inMinutes(-3, "Work", AlarmDays.EVERY_DAY)
      wasArmed(id, late, due)
      restart()
      assertTrue("rings at once", alarm(id)!!.atMs <= System.currentTimeMillis())
      deliver(id, dueMs = due)
      assertEquals("Work", AlarmRinging.current()!!.label)
      assertEquals(late, AlarmScheduler.settledConfig(context, id))
      assertTrue(alarm(id)!!.atMs > System.currentTimeMillis() + 60_000L)
    }
  }

  @Test fun aOneTimeAlarmRingsOnceAndIsUsedUp() {
    for (id in listOf(main, 1)) AlarmTestDevice().use {
      val due = System.currentTimeMillis() - 3 * 60_000L
      wasArmed(id, inMinutes(-3, "Nap", emptySet()), due)
      restart()
      deliver(id, dueMs = due)
      assertEquals(id, AlarmRinging.current()!!.id)
      AlarmRinging.dismiss(context)
      assertFalse(AlarmScheduler.settledConfig(context, id)!!.enabled)
      assertNull(alarm(id))
      damage(); restart()
      assertNull("used up, so it doesn't come back", alarm(id))
      assertEquals(listOf(0, 0), writes())
    }
  }

  /** As for an alarm that can be read: said to be missed, and on for its next time. */
  @Test fun anAlarmMissedWhileThePortalWasOffStaysOn() {
    for (days in listOf(emptySet(), AlarmDays.EVERY_DAY)) AlarmTestDevice().use {
      val due = System.currentTimeMillis() - 30 * 60_000L
      val missed = inMinutes(-30, "Work", days)
      wasArmed(main, missed, due)
      restart(); restart()
      assertEquals("said once", listOf(AlarmLedger.Missed(main, "Work", due)), ledger().missed)
      assertEquals(missed, AlarmConfig.load(context))
      assertEquals(AlarmConfig.nextTrigger(missed), alarm()!!.atMs)
    }
  }

  @Test fun aSkippedRingStaysSkippedAndCanBeGivenBack() = device.use {
    AlarmSkipConfig.setEnabled(context, true)
    start()
    for (id in listOf(main, 1)) AlarmScheduler.skipNext(context, MoreAlarms.Alarm(id, daily), first)
    val following = alarm()!!.atMs
    assertTrue(following > first)
    damage(); restart()
    for (id in listOf(main, 1)) {
      assertEquals("$id", following, alarm(id)!!.atMs)
      assertEquals(first, AlarmScheduler.upcoming(context).first { it.alarm.id == id }.skippedMs)
      assertEquals(AlarmSkip.Undone.RINGS, AlarmScheduler.undoSkip(context, id))
      assertEquals("$id", first, alarm(id)!!.atMs)
    }
  }

  @Test fun aRepairedAlarmIsChangedAndTurnedOffByHand() = device.use {
    start(); damage(); restart()
    ToolsAlarmEdits.setTime(context, (daily.hour + 5) % 24, daily.minute)
    assertEquals(AlarmConfig.nextTrigger(AlarmConfig.load(context)), alarm()!!.atMs)
    ToolsAlarmEdits.setEnabled(context, false)
    MoreAlarms.edit(context) { all -> all.filterNot { it.id == 1 } }
    AlarmScheduler.rescheduleMore(context)
    restart()
    for (id in listOf(main, 1)) assertNull("$id", alarm(id))
    assertNotNull(alarm(2))
  }

  @Test fun jarvisTurnsOffTheOnlyAlarmByTimeOrName() {
    val time = "%02d:%02d".format(java.util.Locale.ROOT, daily.hour, daily.minute)
    for (which in listOf("time" to time, "label" to "work")) for (id in listOf(main, 1)) AlarmTestDevice().use {
      if (id == main) AlarmConfig.save(context, daily) else MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(1, daily)) }
      AlarmScheduler.reschedule(context)
      damage(); restart()
      val reply = HearthpaneAlarms(HearthpaneHouseholdTools.alarmBook(context))
          .invoke(JSONObject().put("action", "cancel").put(which.first, which.second).toString())
      assertTrue(reply.toString(), reply.getString("message").startsWith("Turned off the alarm"))
      assertNull(alarm(id))
      restart()
      assertNull(alarm(id))
    }
  }

  // ----- what must not come back

  @Test fun whatWasTurnedOffOrRemovedJustBeforeTheDamageStaysOff() = device.use {
    start()
    ToolsAlarmEdits.setEnabled(context, false)
    MoreAlarms.edit(context) { all -> all.filterNot { it.id == 1 } }
    AlarmScheduler.rescheduleMore(context)
    damage(); restart()
    assertFalse(AlarmConfig.load(context).enabled)
    assertEquals(0, writes()[0])
    assertEquals("the one that was on", listOf(others[1]), MoreAlarms.load(context))
    for (id in listOf(main, 1)) assertNull("$id", alarm(id))
  }

  /** The power went before the ledger was told. */
  @Test fun aStaleLedgerNeverBeatsSettingsThatCanBeRead() = device.use {
    start()
    AlarmConfig.setEnabled(context, false)
    MoreAlarms.edit(context) { emptyList() }
    assertEquals(setOf(0, 1, 2), ledger().armed.keys)
    val before = writes()
    restart()
    assertEquals(before, writes())
    for (id in 0..2) assertNull("$id", alarm(id))
    damage(); restart()
    assertEquals("the ledger was told at that start", listOf(0, 0), writes())
    for (id in 0..2) assertNull("$id", alarm(id))
  }

  @Test fun whatIsSavedBetweenTheDamageAndTheRepairCounts() = device.use {
    start(); damage()
    AlarmConfig.setEnabled(context, false)
    val saved = listOf(MoreAlarms.Alarm(2, daily.copy(label = "New")))
    MoreAlarms.edit(context) { saved }
    val before = writes()
    restart()
    assertEquals(before, writes())
    assertFalse(AlarmConfig.load(context).enabled)
    assertEquals(saved, MoreAlarms.load(context))
    for (id in listOf(main, 1)) assertNull("$id", alarm(id))
    assertEquals(first, alarm(2)!!.atMs)
  }

  @Test fun aListSavedWhileTheRepairIsUnderWayCounts() = device.use {
    start(); damage()
    val saved = listOf(MoreAlarms.Alarm(2, daily.copy(label = "New")))
    var opened = 0
    Mockito.doAnswer { call ->
      val name = call.getArgument<String>(0)
      // Opened first to see what is on, then to repair.
      if (name == MoreAlarms.PREFS && ++opened == 2) MoreAlarms.edit(context) { saved }
      prefs(name)
    }.`when`(context).getSharedPreferences(Mockito.anyString(), Mockito.anyInt())
    restart()
    assertEquals(saved, MoreAlarms.load(context))
    assertNull(alarm(1))
    assertEquals(first, alarm(2)!!.atMs)
  }

  @Test fun neverSavedIsNotDamaged() = device.use {
    restart()
    assertEquals(listOf(0, 0), writes())
    assertTrue(armed.isEmpty() && ledger().armed.isEmpty())
  }

  @Test fun aListDamagedInPartIsLeftAsItIs() = device.use {
    start()
    val list = """[{"id":1},${MoreAlarms.encode(listOf(others[1])).removePrefix("[")}"""
    put(MoreAlarms.PREFS, "alarms" to list)
    restart()
    assertEquals(list, prefs(MoreAlarms.PREFS).getString("alarms", null))
    assertEquals(0, prefs(MoreAlarms.PREFS).writeCount)
    assertNull(alarm(1))
    assertNotNull(alarm(2))
  }

  // ----- what can't be repaired rings as before

  @Test fun aFullDiskLeavesTheAlarmsArmedUntilItWorksAgain() = device.use {
    start(); damage()
    prefs(AlarmConfig.PREFS).failCommits = true
    prefs(MoreAlarms.PREFS).failCommits = true
    restart()
    assertTrue(prefs(AlarmConfig.PREFS).all.isEmpty() && prefs(MoreAlarms.PREFS).all.isEmpty())
    for (id in 0..1) assertEquals("$id", first, alarm(id)!!.atMs)
    deliver(main)
    assertEquals(main to "Work", AlarmRinging.current()!!.let { it.id to it.label })
    AlarmRinging.dismiss(context)
    assertNull("it rang once", alarm())
    prefs(AlarmConfig.PREFS).failCommits = false
    prefs(MoreAlarms.PREFS).failCommits = false
    restart()
    assertEquals(others, MoreAlarms.load(context))
    assertNull("nothing says any more that it was on", alarm())
  }

  @Test fun oneRefusedRepairDoesNotStopTheOther() = device.use {
    start(); damage()
    prefs(AlarmConfig.PREFS).failCommits = true
    restart()
    assertEquals(others, MoreAlarms.load(context))
    assertEquals(first, alarm()!!.atMs)
  }

  @Test fun aListTheLedgerCantTellInFullIsNotSavedWithoutTheRest() = device.use {
    start(); damage()
    AlarmLedgerStore.edit(context) { it.copy(armed = it.armed + (1 to it.armed.getValue(1).copy(spec = "7:0"))) }
    restart()
    assertEquals(0, prefs(MoreAlarms.PREFS).writeCount)
    for (id in 1..2) assertNotNull("$id", alarm(id))
    assertEquals("the main alarm has its own file", daily, AlarmConfig.load(context))
  }

  @Test fun aTimeSavedOverTheDamageIsNotOverwritten() = device.use {
    start(); damage()
    AlarmConfig.setHour(context, (daily.hour + 5) % 24)
    restart()
    assertEquals((daily.hour + 5) % 24, AlarmConfig.load(context).hour)
    assertEquals(1, prefs(AlarmConfig.PREFS).writeCount)
    assertEquals("armed as before", first, alarm()!!.atMs)
  }

  // ----- once, under the locks

  @Test fun healthyAlarmsAreNeverWrittenAndARepairIsWrittenOnce() = device.use {
    start()
    val healthy = writes()
    restart()
    assertEquals(healthy, writes())
    damage(); restart()
    assertEquals(listOf(1, 1), writes())
    val armedFor = (0..2).map { alarm(it)!!.atMs }
    restart()
    assertEquals(listOf(1, 1), writes())
    assertEquals(armedFor, (0..2).map { alarm(it)!!.atMs })
    assertEquals(others, MoreAlarms.load(context))
  }

  @Test fun eachFileIsRepairedUnderItsOwnLockOnly() = device.use {
    start(); damage()
    val held = mutableMapOf<String, Pair<Boolean, Boolean>>()
    val opened = mutableMapOf<String, Int>()
    Mockito.doAnswer { call ->
      val name = call.getArgument<String>(0)
      val nth = (opened[name] ?: 0) + 1
      opened[name] = nth
      // Opened first to see what is on, then to repair.
      if (nth == 2) held[name] = Thread.holdsLock(AlarmConfig.lock) to Thread.holdsLock(AlarmScheduler.moreLock)
      prefs(name)
    }.`when`(context).getSharedPreferences(Mockito.anyString(), Mockito.anyInt())
    restart()
    assertEquals(true to false, held[AlarmConfig.PREFS])
    assertEquals(false to true, held[MoreAlarms.PREFS])
    assertEquals(daily, AlarmConfig.load(context))
  }
}
