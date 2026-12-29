/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.jarvis.AlarmDays
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Skipping through the real scheduler, ledger and settings; only Android itself is faked. */
class AlarmSkipSchedulingTest {
  private val device = AlarmTestDevice()
  private val main = MoreAlarms.MAIN_ID

  /** Every day, three hours from now. */
  private val daily = Calendar.getInstance().apply { add(Calendar.MINUTE, 180) }.let {
    AlarmConfig.Config(true, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE), "Work", AlarmDays.EVERY_DAY)
  }
  private val first = AlarmConfig.nextTrigger(daily)!!
  private val second = AlarmConfig.nextTrigger(daily, Calendar.getInstance().apply { timeInMillis = first })!!
  private val otherHour = (daily.hour + 5) % 24

  /** The main alarm and others 1 and 2, all at the same time. */
  private fun AlarmTestDevice.start() {
    AlarmConfig.save(context, daily)
    MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(1, daily), MoreAlarms.Alarm(2, daily)) }
    AlarmScheduler.reschedule(context)
  }

  private fun AlarmTestDevice.skip(id: Int = main) =
      AlarmScheduler.skipNext(context, MoreAlarms.Alarm(id, daily), first)

  private fun AlarmTestDevice.stored() = AlarmSkipStore.load(context)
  private fun AlarmTestDevice.assertRings(atMs: Long, id: Int = main) = assertEquals(atMs, alarm(id)!!.atMs)

  // ----- nothing changes until somebody skips

  @Test fun withoutASkipEveryAlarmIsArmedAsBeforeAndNothingIsWritten() = device.use {
    start()
    AlarmScheduler.recover(context)
    for (id in 0..2) assertRings(first, id)
    assertEquals(0, prefs(AlarmSkipStore.PREFS).writeCount)
  }

  // ----- skip and undo

  @Test fun theFollowingRingIsArmedAtOnceAndTheOtherAlarmsStay() {
    for (skippedId in listOf(main, 1)) AlarmTestDevice().use {
      start()
      assertEquals(AlarmSkip.Outcome.Skipped(first, second), skip(skippedId))
      for (id in 0..2) assertRings(if (id == skippedId) second else first, id)
      assertEquals(second, ledger().armed.getValue(skippedId).atMs)
      val told = AlarmScheduler.upcoming(context).associateBy { it.alarm.id }
      assertEquals(first to second, told.getValue(skippedId).let { it.skippedMs to it.nextMs })
      assertEquals(null to first, told.getValue(2).let { it.skippedMs to it.nextMs })
    }
  }

  @Test fun undoBringsTheRingBack() = device.use {
    start(); skip()
    AlarmScheduler.undoSkip(context, main)
    assertRings(first)
    assertEquals(first, ledger().armed.getValue(main).atMs)
    assertTrue(stored().isEmpty())
  }

  @Test fun skippingTheSameRingTwiceSkipsOneRing() = device.use {
    start(); skip()
    assertEquals(AlarmSkip.Outcome.Skipped(first, second), skip())
    assertRings(second)
    assertEquals(AlarmSkip.Outcome.Refused(AlarmSkip.Refusal.CHANGED),
        AlarmScheduler.skipNext(context, MoreAlarms.Alarm(main, daily), second))
    assertRings(second)
  }

  @Test fun aRefusedSkipChangesNothing() = device.use {
    val once = daily.copy(days = emptySet())
    AlarmConfig.save(context, once)
    AlarmScheduler.reschedule(context)
    val armed = alarm()
    assertEquals(AlarmSkip.Outcome.Refused(AlarmSkip.Refusal.ONE_TIME),
        AlarmScheduler.skipNext(context, MoreAlarms.Alarm(main, once), first))
    assertEquals(AlarmSkip.Outcome.Refused(AlarmSkip.Refusal.CHANGED),
        AlarmScheduler.skipNext(context, MoreAlarms.Alarm(3, daily), first))
    assertSame(armed, alarm())
    assertEquals(0, prefs(AlarmSkipStore.PREFS).writeCount)
  }

  @Test fun aSnoozeIsLeftAlone() = device.use {
    start()
    AlarmScheduler.snooze(context, main, "Work", 9)
    val snoozed = snooze()
    skip()
    AlarmScheduler.undoSkip(context, main)
    assertNotNull(snoozed)
    assertSame(snoozed, snooze())
    assertTrue(main in ledger().snoozes)
  }

  // ----- restarts

  @Test fun itHoldsThroughARebootAndAnAppUpdate() = device.use {
    start(); skip(); skip(2)
    AlarmScheduler.recover(context) // the new version's first start
    assertRings(second); assertRings(first, 1); assertRings(second, 2)
    reboot()
    AlarmScheduler.recover(context)
    assertRings(second); assertRings(first, 1); assertRings(second, 2)
    assertEquals("measured again on this boot's clock", boot, stored().getValue(main).boot)
    assertTrue(ledger().missed.isEmpty())
  }

  @Test fun anotherAlarmRingingLeavesIt() = device.use {
    start(); skip(2)
    deliver(1)
    assertRings(second, 2)
  }

  // ----- what ends it

  @Test fun anEditEndsItEvenWhenTheOldTimeComesBack() = device.use {
    start(); skip()
    ToolsAlarmEdits.setTime(context, otherHour, daily.minute)
    ToolsAlarmEdits.setTime(context, daily.hour, daily.minute)
    assertRings(first)
    assertTrue(stored().isEmpty())
  }

  @Test fun switchingOffAndOnEndsIt() = device.use {
    start(); skip()
    ToolsAlarmEdits.setEnabled(context, false)
    assertNull(alarm())
    ToolsAlarmEdits.setEnabled(context, true)
    assertRings(first)
  }

  @Test fun anotherAlarmInARemovedAlarmsSlotIsNotSkipped() = device.use {
    start(); skip(1)
    MoreAlarms.edit(context) { all -> all.filterNot { it.id == 1 } }
    AlarmScheduler.rescheduleMore(context)
    assertNull(alarm(1))
    MoreAlarms.edit(context) { MoreAlarms.put(it, MoreAlarms.Alarm(1, daily)) }
    AlarmScheduler.rescheduleMore(context)
    assertRings(first, 1)
  }

  @Test fun savingTheSameAlarmAgainEndsIt() = device.use {
    start(); skip(1); skip()
    saveChangedAlarm(context, MoreAlarms.Alarm(1, daily), daily)
    assertRings(first, 1)
    assertRings(second)
    AlarmScheduler.forgetSkip(context, main) // as Jarvis does after "set an alarm for 7"
    AlarmScheduler.reschedule(context)
    assertRings(first)
  }

  @Test fun anotherTimeZoneEndsIt() {
    val home = TimeZone.getDefault()
    try {
      device.use {
        start(); skip()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kathmandu")) // UTC+5:45, so no zone's minutes match
        AlarmScheduler.recover(context)
        assertTrue(stored().isEmpty())
        assertRings(AlarmConfig.nextTrigger(daily)!!)
      }
    } finally {
      TimeZone.setDefault(home)
    }
  }

  @Test fun onceItsTimeHasPassedAClockPutBackDoesNotReviveIt() = device.use {
    start(); skip()
    elapsedMs += 4 * 60 * 60_000L // four hours went by, and the clock was then put back to now
    AlarmScheduler.recover(context)
    assertRings(first)
    assertTrue(stored().isEmpty())
  }

  // ----- the disk

  @Test fun aSkipTheDiskRefusesIsAnErrorAndTheAlarmStaysArmed() = device.use {
    start()
    val armed = alarm()
    val before = ledger()
    prefs(AlarmSkipStore.PREFS).failCommits = true
    assertThrows(AlarmNotSavedException::class.java) { skip() }
    assertSame(armed, alarm())
    assertEquals(before, ledger())
    assertTrue(stored().isEmpty())
    assertNull(AlarmScheduler.upcoming(context).first().skippedMs)
  }

  @Test fun anUndoTheDiskRefusesRingsAnywayAlsoAfterARestart() = device.use {
    start(); skip()
    val onDisk = prefs(AlarmSkipStore.PREFS).getString(AlarmSkipStore.KEY, null)
    prefs(AlarmSkipStore.PREFS).failCommits = true
    assertThrows(AlarmNotSavedException::class.java) { AlarmScheduler.undoSkip(context, main) }
    assertRings(first)
    put(AlarmSkipStore.PREFS, AlarmSkipStore.KEY to onDisk)
    reboot()
    AlarmScheduler.recover(context)
    assertRings(first)
    assertTrue(stored().isEmpty())
  }

  @Test fun aPowerCutHalfWayThroughASkipRings() = device.use {
    start()
    AlarmSkipStore.save(context, AlarmSkip.of(main, daily, first, AlarmLedgerStore.now(context)))
    reboot() // before anything was armed for the following ring
    AlarmScheduler.recover(context)
    assertRings(first)
  }

  @Test fun aDamagedStoreMeansNoSkip() {
    for (damage in listOf<Any>("not json", "[{\"id\":0}]", 7)) AlarmTestDevice().use {
      start(); skip()
      put(AlarmSkipStore.PREFS, AlarmSkipStore.KEY to damage)
      reboot()
      AlarmScheduler.recover(context)
      for (id in 0..2) assertRings(first, id)
      assertNull(AlarmScheduler.upcoming(context).first().skippedMs)
    }
  }

  // ----- the ledger and the locks

  @Test fun aLedgerWrittenByAClockAheadOfThisOneStillForgetsTheSkippedRing() = device.use {
    start()
    val now = AlarmLedgerStore.now(context)
    AlarmLedgerStore.edit(context) { AlarmLedger().armedFor(main, "Work", AlarmLedger.spec(daily), first,
        now.copy(wallMs = now.wallMs + 2 * 60 * 60_000L)) }
    skip()
    assertEquals(second, ledger().armed.getValue(main).atMs)
  }

  @Test fun aSkipIsSavedUnderItsAlarmsOwnLock() {
    for (id in listOf(main, 1)) AlarmTestDevice().use {
      start()
      val held = mutableListOf<Pair<Boolean, Boolean>>()
      org.mockito.Mockito.doAnswer { call ->
        val name = call.getArgument<String>(0)
        if (name == AlarmSkipStore.PREFS)
          held += Thread.holdsLock(AlarmConfig.lock) to Thread.holdsLock(AlarmScheduler.moreLock)
        prefs(name)
      }.`when`(context).getSharedPreferences(org.mockito.Mockito.anyString(), org.mockito.Mockito.anyInt())
      skip(id)
      assertEquals(setOf((id == main) to (id != main)), held.toSet())
    }
  }
}
