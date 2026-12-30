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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/**
 * Alarm settings that can't be read. Android gives an empty file for a damaged one, so an alarm that was on then reads
 * as off or gone. In doubt it rings; one that was really turned off or removed does not.
 */
class AlarmUnreadableTest {
  private val device = AlarmTestDevice()
  private val main = MoreAlarms.MAIN_ID

  /** Every day, three hours from now. */
  private val daily = Calendar.getInstance().apply { add(Calendar.MINUTE, 180) }.let {
    AlarmConfig.Config(true, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE), "Work", AlarmDays.EVERY_DAY)
  }
  private val first = AlarmConfig.nextTrigger(daily)!!

  /** The main alarm and others 1 and 2, all at the same time. */
  private fun AlarmTestDevice.start() {
    AlarmConfig.save(context, daily)
    MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(1, daily), MoreAlarms.Alarm(2, daily)) }
    AlarmScheduler.reschedule(context)
  }

  private fun AlarmTestDevice.damage(others: String? = null) {
    damageFile(AlarmConfig.PREFS)
    if (others == null) damageFile(MoreAlarms.PREFS) else put(MoreAlarms.PREFS, "alarms" to others)
  }

  /** Opening [name]'s settings fails. */
  private fun AlarmTestDevice.failToOpen(name: String) {
    Mockito.doAnswer { call ->
      val opened = call.getArgument<String>(0)
      check(opened != name) { "can't be opened" }
      prefs(opened)
    }.`when`(context).getSharedPreferences(Mockito.anyString(), Mockito.anyInt())
  }

  @Test fun aDeliveredAlarmRingsThoughItsSettingsAreDamaged() {
    for (id in listOf(main, 1)) for (others in listOf(null, "", "not json")) AlarmTestDevice().use {
      start(); damage(others)
      deliver(id)
      val ring = AlarmRinging.current()
      assertNotNull("$id $others", ring)
      assertEquals(id to "Work", ring!!.id to ring.label)
    }
  }

  @Test fun aDeliveredAlarmRingsThoughItsSettingsCantBeOpened() {
    for (id in listOf(main, 1)) AlarmTestDevice().use {
      start()
      failToOpen(if (id == main) AlarmConfig.PREFS else MoreAlarms.PREFS)
      deliver(id)
      assertEquals(id, AlarmRinging.current()?.id)
    }
  }

  @Test fun anAlarmArmedByAVersionThatDidNotSayItsTimeRingsToo() = device.use {
    start(); damage()
    deliver(main, dueMs = 0L)
    assertEquals(main, AlarmRinging.current()?.id)
  }

  @Test fun anAlarmReallyTurnedOffOrRemovedStaysSilent() = device.use {
    start()
    AlarmConfig.setEnabled(context, false)
    MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(2, daily.copy(enabled = false))) }
    // On their way already when they were turned off; the ledger still has them.
    for (id in 0..2) {
      deliver(id)
      assertNull("$id", AlarmRinging.current())
    }
    MoreAlarms.edit(context) { emptyList() }
    deliver(2)
    assertNull(AlarmRinging.current())
  }

  @Test fun aRingWritesNothingOverDamagedSettingsAndTheOthersStayArmed() = device.use {
    start(); damage("not json")
    deliver(1)
    assertEquals("not json", prefs(MoreAlarms.PREFS).getString("alarms", null))
    assertEquals(0, prefs(MoreAlarms.PREFS).writeCount)
    assertNull("it rang once; its next ring is not rebuilt from the ledger", alarm(1))
    assertEquals(first, alarm(2)!!.atMs)
  }

  @Test fun damagedAlarmsStayArmedThroughAnAppStartAndAReboot() {
    for (restart in listOf(false, true)) AlarmTestDevice().use {
      start(); damage("not json")
      if (restart) reboot()
      AlarmScheduler.recover(context)
      AlarmScheduler.reschedule(context)
      for (id in 0..2) assertEquals("$restart $id", first, alarm(id)?.atMs)
    }
  }

  @Test fun whatIsSavedAfterwardsCountsAgain() = device.use {
    start(); damage()
    AlarmConfig.setEnabled(context, false)
    MoreAlarms.edit(context, always = true) { emptyList() }
    AlarmScheduler.reschedule(context)
    for (id in 0..2) assertNull("$id", alarm(id))
    assertTrue(ledger().armed.isEmpty())
  }

  /** Not repaired ([AlarmRepairTest]): there is no file, and the disk refuses. */
  @Test fun aDamagedAlarmDueWhileThePortalWasOffRingsOnlyIfThatWasJustNow() {
    for (minutesAgo in listOf(3, 30)) AlarmTestDevice().use {
      prefs(AlarmConfig.PREFS).failCommits = true
      val due = System.currentTimeMillis() - minutesAgo * 60_000L
      AlarmLedgerStore.edit(context) {
        it.armedFor(main, "Work", AlarmLedger.spec(daily), due, AlarmLedger.Moment(due - 1, 5L, boot))
      }
      reboot()
      AlarmScheduler.recover(context)
      if (minutesAgo == 3) {
        assertTrue(alarm()!!.atMs <= System.currentTimeMillis())
        assertTrue(ledger().missed.isEmpty())
      } else {
        assertNull(alarm())
        AlarmScheduler.recover(context)
        assertEquals("said once", listOf(AlarmLedger.Missed(main, "Work", due)), ledger().missed)
        assertTrue(ledger().armed.isEmpty())
      }
    }
  }

  @Test fun anAlarmReallyRemovedIsNotCalledMissed() = device.use {
    val due = System.currentTimeMillis() - 30 * 60_000L
    AlarmConfig.save(context, daily.copy(enabled = false))
    MoreAlarms.edit(context) { emptyList() }
    AlarmLedgerStore.edit(context) {
      val before = AlarmLedger.Moment(due - 1, 5L, boot)
      it.armedFor(main, "Work", AlarmLedger.spec(daily), due, before).armedFor(1, "Work", AlarmLedger.spec(daily), due, before)
    }
    reboot()
    AlarmScheduler.recover(context)
    assertTrue(ledger().missed.isEmpty())
  }

  @Test fun turningEverythingOffTurnsOffWhatCantBeRead() = device.use {
    start(); damage("not json")
    assertEquals(listOf(first, first, first), AlarmScheduler.turnOffUnreadable(context))
    AlarmScheduler.recover(context)
    for (id in 0..2) {
      assertNull("$id", alarm(id))
      deliver(id)
      assertNull("$id", AlarmRinging.current())
    }
    assertTrue(ledger().armed.isEmpty())
  }

  @Test fun turningOffWhatCantBeReadLeavesReadableAlarmsAlone() = device.use {
    assertTrue("nothing was ever saved", AlarmScheduler.turnOffUnreadable(context).isEmpty())
    assertEquals(0, prefs(AlarmConfig.PREFS).writeCount + prefs(MoreAlarms.PREFS).writeCount)
    start()
    put(AlarmConfig.PREFS)
    val writes = prefs(MoreAlarms.PREFS).writeCount
    assertEquals(listOf(first), AlarmScheduler.turnOffUnreadable(context))
    assertNull(alarm())
    assertEquals(writes, prefs(MoreAlarms.PREFS).writeCount)
    for (id in 1..2) assertEquals(first, alarm(id)!!.atMs)
  }

  @Test fun whatTheDiskRefusesToTurnOffStaysArmed() = device.use {
    start(); damage()
    prefs(AlarmConfig.PREFS).failCommits = true
    assertThrows(AlarmNotSavedException::class.java) { AlarmScheduler.turnOffUnreadable(context) }
    for (id in 0..2) assertEquals(first, alarm(id)!!.atMs)
  }

  @Test fun anAppStartGoesOnThoughSettingsCantBeOpened() {
    for (name in listOf(AlarmConfig.PREFS, MoreAlarms.PREFS)) AlarmTestDevice().use {
      start()
      failToOpen(name)
      reboot()
      AlarmScheduler.recover(context)
      for (id in 0..2) assertEquals("$name $id", first, alarm(id)?.atMs)
    }
  }

  @Test fun undoingTheSkipOfAnAlarmThatCantBeReadLeavesItArmed() = device.use {
    AlarmSkipConfig.setEnabled(context, true)
    start()
    for (id in listOf(main, 1)) AlarmScheduler.skipNext(context, MoreAlarms.Alarm(id, daily), first)
    val following = alarm()!!.atMs
    assertTrue(following > first)
    damage()
    assertEquals(AlarmSkip.Undone.NOT_SKIPPED, AlarmScheduler.undoSkip(context, main))
    AlarmSkipConfig.setEnabled(context, false)
    AlarmScheduler.endSkips(context)
    assertTrue(AlarmSkipStore.load(context).isEmpty())
    for (id in listOf(main, 1)) assertEquals("$id", following, ledger().armed.getValue(id).atMs)
    // Saved again at the next app start: with nothing skipped any more, the ring is back.
    reboot()
    AlarmScheduler.recover(context)
    for (id in listOf(main, 1)) assertEquals("$id", first, alarm(id)!!.atMs)
  }

  @Test fun settingsThatCantBeOpenedCloseNoScreen() {
    for (name in listOf(AlarmConfig.PREFS, MoreAlarms.PREFS)) AlarmTestDevice().use {
      start()
      assertEquals(daily, AlarmConfig.loadForScreen(context))
      assertEquals(listOf(1, 2), MoreAlarms.loadForScreen(context).map { it.id })
      failToOpen(name)
      assertEquals(name != AlarmConfig.PREFS, AlarmConfig.loadForScreen(context).enabled)
      assertEquals(name == MoreAlarms.PREFS, MoreAlarms.loadForScreen(context).isEmpty())
      AlarmConfig.observeSnapshot(context) {}.invoke()
      MoreAlarms.observe(context) {}.invoke()
      assertNull("not said to be off", alarmFactsOrNull(context))
      assertTrue("an update waits", AlarmWatch.near(context, System.currentTimeMillis(), 1L))
    }
  }

  @Test fun theAlarmAndSunrisePagesStayOpenAndSaveNothingOverSettingsTheyCantRead() = device.use {
    start()
    val open = alarmSettingsEditor(context)
    assertTrue(open.snapshot.enabled)
    val saved = prefs(AlarmConfig.PREFS).getAll()
    failToOpen(AlarmConfig.PREFS)
    assertEquals("already open", daily, open.refresh())
    assertEquals("opened now", daily, alarmSettingsEditor(context).snapshot)
    assertTrue(open.unread)
    assertEquals(ShownAlarm.CANT_CHANGE, ShownAlarm.saveError(
        assertThrows(AlarmsUnreadableException::class.java) { open.toggleDay(Calendar.MONDAY) }))
    assertEquals(saved, prefs(AlarmConfig.PREFS).getAll())
    assertEquals(first, alarm()!!.atMs)
    failToOpen("immortal_sunrise")
    assertEquals(false, SunriseConfig.loadForScreen(context).enabled)
  }

  @Test fun theSwitchSilencesADamagedAlarmAndTheOthersStay() = device.use {
    start()
    damageFile(AlarmConfig.PREFS)
    val page = alarmSettingsEditor(context)
    assertEquals("on, at its real time", daily, page.snapshot)
    assertTrue(page.unread)
    assertEquals(false, page.setEnabled(false).enabled)
    assertEquals(false, page.unread)
    assertNull(alarm())
    for (id in 1..2) assertEquals("$id", first, alarm(id)!!.atMs)
    reboot()
    AlarmScheduler.recover(context)
    assertNull(alarm())
  }

  /** The settings, which still say it is on, can be opened again. */
  private fun AlarmTestDevice.openAgain() {
    Mockito.doAnswer { call -> prefs(call.getArgument<String>(0)) }
        .`when`(context).getSharedPreferences(Mockito.anyString(), Mockito.anyInt())
  }

  @Test fun anAlarmThatCantBeOpenedStaysOffAfterARestartUntilItIsTurnedOnAgain() = device.use {
    start()
    failToOpen(AlarmConfig.PREFS)
    val page = alarmSettingsEditor(context)
    assertEquals("saved in the ledger: nothing to warn of", false, page.setEnabled(false).enabled)
    assertEquals(false, page.unread)
    AlarmScheduler.reschedule(context)
    assertNull(alarm())
    assertEquals(first, alarm(1)!!.atMs)
    assertThrows(Exception::class.java) { page.setEnabled(true) }
    openAgain()
    reboot()
    AlarmScheduler.recover(context)
    assertNull(alarm())
    assertEquals(false, alarmSettingsEditor(context).snapshot.enabled || ShownAlarm.of(context).config.enabled)
    assertEquals("as it was", daily, alarmSettingsEditor(context).setEnabled(true))
    assertEquals(first, alarm()!!.atMs)
    assertTrue(ledger().keptOff.isEmpty())
  }

  @Test fun turningItOnAgainThatIsNotSavedLeavesItOff() = device.use {
    start()
    failToOpen(AlarmConfig.PREFS)
    alarmSettingsEditor(context).setEnabled(false)
    openAgain()
    prefs(AlarmConfig.PREFS).failCommits = true
    assertThrows(AlarmNotSavedException::class.java) { alarmSettingsEditor(context).setEnabled(true) }
    assertEquals(false, AlarmConfig.load(context).enabled)
    assertNull(alarm())
  }

  /** The mark that keeps it off is still on the disk: called on now, it would be silent after a restart. */
  @Test fun turningItOnFailsWhenTheLedgerCantForgetThatItWasOff() = device.use {
    start(); light()
    for (name in listOf(AlarmConfig.PREFS, sunrise)) {
      failToOpen(name)
      if (name == sunrise) SunriseConfig.setEnabled(context, false) else alarmSettingsEditor(context).setEnabled(false)
      openAgain()
    }
    val off = setOf(main, WakeLightState.LEDGER_ID)
    prefs(AlarmLedgerStore.PREFS).failCommits = true
    assertThrows(AlarmNotSavedException::class.java) { alarmSettingsEditor(context).setEnabled(true) }
    assertThrows(AlarmNotSavedException::class.java) {
      applySunriseSettingEdit(context, SunriseSettingEdit.Scalar("enabled", true))
    }
    assertEquals(off, ledger().keptOff)
    assertEquals(false, AlarmConfig.load(context).enabled || SunriseConfig.load(context).enabled)
    prefs(AlarmLedgerStore.PREFS).failCommits = false
    assertTrue(alarmSettingsEditor(context).setEnabled(true).enabled)
    assertTrue(applySunriseSettingEdit(context, SunriseSettingEdit.Scalar("enabled", true)))
    assertTrue(ledger().keptOff.isEmpty())
    assertEquals(first, alarm()!!.atMs)
    assertEquals(first, armed[SUNRISE_RC]!!.atMs)
  }

  @Test fun onlyWhenTheLedgerIsNotSavedEitherDoesTheSwitchWarn() = device.use {
    start()
    failToOpen(AlarmConfig.PREFS)
    prefs(AlarmLedgerStore.PREFS).failCommits = true
    val page = alarmSettingsEditor(context)
    assertThrows(AlarmSilencedException::class.java) { page.setEnabled(false) }
    assertEquals(false, page.snapshot.enabled)
    assertNull(alarm())
  }

  @Test fun anAlarmThatCanBeReadStaysOnWhenTurningItOffIsNotSaved() = device.use {
    start()
    prefs(AlarmConfig.PREFS).failCommits = true
    val page = alarmSettingsEditor(context)
    assertThrows(AlarmNotSavedException::class.java) { page.setEnabled(false) }
    assertTrue(page.refresh().enabled)
    assertEquals(first, alarm()!!.atMs)
  }

  @Test fun aSunriseThatCantBeOpenedStopsNoAlarmAndStaysArmed() = device.use {
    start()
    put("immortal_sunrise", "enabled" to true, "hour" to daily.hour, "minute" to daily.minute,
        "days" to setOf("1", "2", "3", "4", "5", "6", "7"))
    SunriseScheduler.reschedule(context)
    val light = armed[SUNRISE_RC]
    assertNotNull(light)
    failToOpen("immortal_sunrise")
    SunriseScheduler.reschedule(context)
    AlarmScheduler.recover(context)
    assertEquals(light, armed[SUNRISE_RC])
    assertTrue(WakeLightState.LEDGER_ID in ledger().armed)
    reboot()
    AlarmScheduler.recover(context)
    for (id in 0..2) assertEquals("$id", first, alarm(id)!!.atMs)
  }

  private val sunrise = "immortal_sunrise"

  /** The light at the alarms' time, on [days], armed. */
  private fun AlarmTestDevice.light(days: Set<Int> = AlarmDays.EVERY_DAY) {
    SunriseConfig.save(context, SunriseConfig.Config(true, daily.hour, daily.minute, 35, false, days))
    SunriseScheduler.reschedule(context)
  }

  private fun AlarmTestDevice.deliverLight() {
    armed.remove(SUNRISE_RC)
    val fire = Mockito.mock(android.content.Intent::class.java)
    Mockito.`when`(fire.action).thenReturn(SunriseScheduler.ACTION_FIRE)
    Mockito.`when`(fire.getLongExtra(AlarmLateness.EXTRA_DUE, 0L)).thenReturn(System.currentTimeMillis())
    SunriseReceiver().onReceive(context, fire)
  }

  @Test fun anArmedLightWithADamagedFileComesOnAndSavesNothing() {
    for (days in listOf(AlarmDays.EVERY_DAY, emptySet())) AlarmTestDevice().use {
      light(days)
      damageFile(sunrise)
      deliverLight()
      assertEquals("$days", 20, WakeLightState.current()?.rampMinutes)
      assertEquals(0, prefs(sunrise).writeCount)
    }
  }

  @Test fun aRepeatingLightThatCantBeReadIsArmedForItsNextDayAndAOneTimeOneIsOver() {
    for (damaged in listOf(true, false)) for (days in listOf(AlarmDays.EVERY_DAY, emptySet())) AlarmTestDevice().use {
      light(days)
      if (damaged) damageFile(sunrise) else failToOpen(sunrise)
      deliverLight()
      assertNotNull(WakeLightState.current())
      assertEquals("$damaged $days", first.takeIf { days.isNotEmpty() }, armed[SUNRISE_RC]?.atMs)
      SunriseScheduler.reschedule(context)
      assertEquals("$damaged $days", first.takeIf { days.isNotEmpty() }, armed[SUNRISE_RC]?.atMs)
    }
  }

  @Test fun aOneTimeLightThatRangUnreadDoesNotComeOnAgainWhenItCanBeRead() {
    for (days in listOf(emptySet(), AlarmDays.EVERY_DAY)) AlarmTestDevice().use {
      light(days)
      failToOpen(sunrise)
      deliverLight()
      assertNotNull(WakeLightState.current())
      openAgain()
      reboot()
      AlarmScheduler.recover(context)
      assertEquals("$days", first.takeIf { days.isNotEmpty() }, armed[SUNRISE_RC]?.atMs)
      assertEquals("$days", days.isNotEmpty(), SunriseConfig.load(context).enabled)
      SunriseConfig.setEnabled(context, true)
      SunriseScheduler.reschedule(context)
      assertEquals("set again", first, armed[SUNRISE_RC]!!.atMs)
    }
  }

  private val once = daily.copy(days = emptySet())

  /** One-time alarms 0 and 1 rang while [cantRead], and can be read again after a restart. */
  private fun AlarmTestDevice.rangUnread(cantRead: AlarmTestDevice.(String) -> Unit) {
    AlarmConfig.save(context, once)
    MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(1, once), MoreAlarms.Alarm(2, daily)) }
    AlarmScheduler.reschedule(context)
    for ((id, name) in listOf(main to AlarmConfig.PREFS, 1 to MoreAlarms.PREFS)) {
      val saved = prefs(name).getAll().toList().toTypedArray()
      cantRead(name)
      deliver(id)
      assertEquals(id, AlarmRinging.current()?.id)
      AlarmRinging.dismissForTest()
      AlarmLedgerStore.edit(context) { it.ringAnswered() }
      openAgain()
      put(name, *saved)
    }
    reboot()
    AlarmScheduler.recover(context)
  }

  private fun eachWayUnread(test: AlarmTestDevice.() -> Unit) {
    for (cantRead in listOf<AlarmTestDevice.(String) -> Unit>({ put(it) }, { failToOpen(it) }))
      AlarmTestDevice().use { rangUnread(cantRead); test() }
  }

  @Test fun aOneTimeAlarmThatRangUnreadDoesNotRingAgainWhenItCanBeRead() = eachWayUnread {
    for (id in listOf(main, 1)) assertNull("$id", alarm(id))
    assertEquals("repeats", first, alarm(2)!!.atMs)
    assertEquals(false, AlarmConfig.load(context).enabled)
    assertEquals(listOf(false, true), MoreAlarms.load(context).map { it.config.enabled })
    assertTrue(ledger().missed.isEmpty())
  }

  /** The power went before the ledger heard that they repeat now; it still says one-time. */
  @Test fun aOneTimeAlarmThatRepeatsNowIsNotKeptOffByAnOlderLedger() {
    for (savedByThisStart in listOf(false, true)) AlarmTestDevice().use {
      AlarmConfig.save(context, once)
      MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(1, once)) }
      AlarmScheduler.reschedule(context)
      AlarmConfig.save(context, daily)
      MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(1, daily)) }
      reboot()
      if (savedByThisStart) { // one-time again, and the ledger hears of it
        AlarmConfig.save(context, once.copy(label = "Once"))
        MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(1, once.copy(label = "Once"))) }
        AlarmScheduler.reschedule(context)
      }
      for ((id, name) in listOf(main to AlarmConfig.PREFS, 1 to MoreAlarms.PREFS)) {
        failToOpen(name)
        deliver(id)
        assertEquals(id, AlarmRinging.current()?.id)
        AlarmRinging.dismissForTest()
        AlarmLedgerStore.edit(context) { it.ringAnswered() }
        openAgain()
      }
      reboot()
      AlarmScheduler.recover(context)
      for (id in listOf(main, 1)) assertEquals("$savedByThisStart $id", first.takeIf { !savedByThisStart }, alarm(id)?.atMs)
    }
  }

  @Test fun anAlarmSetInThatSlotReallyRingsAlsoAfterARestart() {
    val change = { all: List<MoreAlarms.Alarm> -> MoreAlarms.put(all, MoreAlarms.Alarm(1, daily)) }
    for (removedFirst in listOf(true, false)) eachWayUnread {
      ToolsAlarmEdits.setEnabled(context, true)
      if (removedFirst) {
        MoreAlarms.edit(context) { all -> all.filterNot { it.id == 1 } }
        assertTrue(addOtherAlarm(context, daily))
      } else {
        MoreAlarms.edit(context, change = change)
        AlarmScheduler.rescheduleMore(context)
      }
      for (restarted in listOf(false, true)) {
        if (restarted) {
          reboot()
          AlarmScheduler.recover(context)
        }
        for (id in listOf(main, 1)) assertEquals("$removedFirst $restarted $id", first, alarm(id)?.atMs)
      }
      for (id in listOf(main, 1)) {
        deliver(id)
        assertEquals("$removedFirst", id, AlarmRinging.current()?.id)
        AlarmRinging.dismissForTest()
      }
    }
  }

  @Test fun anOtherAlarmIsNotCalledOnWhenItWouldBeSilentAfterARestart() = eachWayUnread {
    val on = { all: List<MoreAlarms.Alarm> -> MoreAlarms.put(all, MoreAlarms.Alarm(1, daily)) }
    for (refuses in listOf(AlarmLedgerStore.PREFS, MoreAlarms.PREFS)) {
      prefs(refuses).failCommits = true
      assertThrows(AlarmNotSavedException::class.java) { MoreAlarms.edit(context, change = on) }
      prefs(refuses).failCommits = false
      assertTrue(refuses, 1 in ledger().keptOff)
      assertEquals(refuses, false, MoreAlarms.load(context).first { it.id == 1 }.config.enabled)
    }
  }

  @Test fun aDamagedLightStaysArmedThroughARestart() = device.use {
    light()
    damageFile(sunrise)
    reboot()
    SunriseScheduler.reschedule(context)
    AlarmScheduler.recover(context)
    assertEquals(first, armed[SUNRISE_RC]!!.atMs)
    // Turned off by hand now, it stays off.
    SunriseConfig.setEnabled(context, false)
    SunriseScheduler.reschedule(context)
    assertNull(armed[SUNRISE_RC])
    deliverLight()
    assertNull(WakeLightState.current())
  }

  @Test fun openingTheSunrisePageIsNoFailedSave() {
    for (damaged in listOf(true, false)) AlarmTestDevice().use {
      light()
      if (damaged) damageFile(sunrise) else failToOpen(sunrise)
      val shown = ShownSunrise.of(context)
      assertTrue(shown.unread && shown.config.enabled)
      assertEquals(Triple(daily.hour, daily.minute, daily.days), Triple(shown.config.hour, shown.config.minute, shown.config.days))
      assertTrue(shown.note(SettingsSaveState().completeRead(0, 0L)).startsWith("Can’t read these settings"))
      if (damaged) {
        SunriseConfig.setEnabled(context, false)
        SunriseScheduler.reschedule(context)
        assertEquals(false, ShownSunrise.of(context).let { it.unread || it.config.enabled })
        assertNull(armed[SUNRISE_RC])
      }
    }
  }

  /** [recover] arms the light itself; arming it before that must hide nothing from it. */
  @Test fun anOverdueLightThatCantBeReadComesOnOrIsReportedMissed() {
    for (damaged in listOf(true, false)) for (rescheduled in listOf(true, false)) for (minutesAgo in listOf(3, 30))
      for (days in listOf(AlarmDays.EVERY_DAY, emptySet())) AlarmTestDevice().use {
        val case = "$damaged $rescheduled $minutesAgo $days"
        light(days)
        val due = System.currentTimeMillis() - minutesAgo * 60_000L
        AlarmLedgerStore.edit(context) { l ->
          l.copy(armed = l.armed.mapValues { (_, a) -> a.copy(atMs = due, setAtMs = due - 1) })
        }
        if (damaged) damageFile(sunrise) else failToOpen(sunrise)
        reboot()
        if (rescheduled) SunriseScheduler.reschedule(context)
        val before = System.currentTimeMillis()
        AlarmScheduler.recover(context)
        if (minutesAgo == 3) {
          assertTrue(case, armed[SUNRISE_RC]!!.atMs in before..System.currentTimeMillis())
          assertTrue(case, ledger().missed.isEmpty())
        } else {
          assertEquals(case, listOf(AlarmLedger.Missed(WakeLightState.LEDGER_ID, WakeLightState.LABEL, due)), ledger().missed)
          assertEquals(case, first.takeIf { days.isNotEmpty() }, armed[SUNRISE_RC]?.atMs)
          AlarmScheduler.recover(context)
          assertEquals("$case: said once", 1, ledger().missed.size)
        }
      }
  }

  @Test fun startingArmsTheLightOnceThroughRecover() {
    for (name in listOf("ImmortalApp", "BootReceiver")) {
      val source = java.io.File("src/main/java/com/immortal/launcher/$name.kt").readText()
      assertTrue(name, "AlarmScheduler.recover(" in source && "SunriseScheduler" !in source)
    }
  }

  /** As the switch on the page, and the phone, turn it off. */
  @Test fun aLightThatCantBeOpenedIsPutOutByItsSwitch() = device.use {
    light()
    failToOpen(sunrise)
    assertTrue(applySunriseSettingEdit(context, SunriseSettingEdit.Scalar("enabled", false)))
    assertNull(armed[SUNRISE_RC])
    assertEquals(false, ShownSunrise.of(context).let { it.unread || it.config.enabled })
    SunriseScheduler.reschedule(context)
    AlarmScheduler.recover(context)
    assertNull(armed[SUNRISE_RC])
    assertTrue(ledger().armed.isEmpty() && ledger().missed.isEmpty())
    assertThrows(AlarmsUnreadableException::class.java) {
      applySunriseSettingEdit(context, SunriseSettingEdit.Scalar("enabled", true))
    }
    openAgain()
    reboot()
    AlarmScheduler.recover(context)
    assertNull("the settings still said on", armed[SUNRISE_RC])
    assertEquals(false, ShownSunrise.of(context).config.enabled)
    assertTrue(applySunriseSettingEdit(context, SunriseSettingEdit.Scalar("enabled", true)))
    assertEquals(first, armed[SUNRISE_RC]!!.atMs)
  }

  @Test fun onlyTurningOffIsSavedOverALightThatReadsEmpty() {
    for (on in listOf(true, false)) AlarmTestDevice().use {
      light()
      if (!on) applySunriseSettingEdit(context, SunriseSettingEdit.Scalar("enabled", false))
      put(sunrise)
      for (edit in listOf(SunriseSettingEdit.Scalar("enabled", true), SunriseSettingEdit.Scalar("chime", true),
          SunriseSettingEdit.Scalar("rampMinutes", 10), SunriseSettingEdit.Time(6, 0), SunriseSettingEdit.Days(setOf(1))))
        assertThrows("$on $edit", AlarmsUnreadableException::class.java) { applySunriseSettingEdit(context, edit) }
      assertThrows(AlarmsUnreadableException::class.java) { SunriseConfig.save(context, SunriseConfig.unread()) }
      assertEquals(0, prefs(sunrise).writeCount)
      assertEquals(first.takeIf { on }, armed[SUNRISE_RC]?.atMs)
      assertTrue(applySunriseSettingEdit(context, SunriseSettingEdit.Scalar("enabled", false)))
      assertNull(armed[SUNRISE_RC])
      assertTrue(applySunriseSettingEdit(context, SunriseSettingEdit.Time(6, 0)))
    }
  }

  @Test fun aLightTurnedOffBeforeTheDamageStaysOff() = device.use {
    light()
    SunriseConfig.setEnabled(context, false)
    SunriseScheduler.reschedule(context)
    damageFile(sunrise)
    reboot()
    SunriseScheduler.reschedule(context)
    AlarmScheduler.recover(context)
    assertNull(armed[SUNRISE_RC])
  }

  /** A change the disk is about to refuse is in memory for a moment; the ring must not take that for the truth. */
  @Test fun theRingReadsItsAlarmUnderTheLockItIsArmedWith() {
    for (id in listOf(main, 1)) AlarmTestDevice().use {
      start()
      var held: Boolean? = null
      Mockito.doAnswer { call ->
        val name = call.getArgument<String>(0)
        if (held == null && name == (if (id == main) AlarmConfig.PREFS else MoreAlarms.PREFS))
          held = Thread.holdsLock(if (id == main) AlarmConfig.lock else AlarmScheduler.moreLock)
        prefs(name)
      }.`when`(context).getSharedPreferences(Mockito.anyString(), Mockito.anyInt())
      deliver(id)
      assertEquals(true, held)
    }
  }

  private companion object {
    /** SunriseScheduler's request code. */
    const val SUNRISE_RC = 0x5A1B
  }
}
