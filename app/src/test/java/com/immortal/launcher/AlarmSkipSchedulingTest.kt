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

  private fun AlarmTestDevice.at(wallMs: Long) = AlarmLedger.Moment(wallMs, elapsedMs, boot)

  /** Says each of [wallMs] in turn, then stays at the last: time that goes by inside one call. */
  private fun AlarmTestDevice.clock(vararg wallMs: Long): () -> AlarmLedger.Moment {
    val left = wallMs.toMutableList()
    return { at(if (left.size > 1) left.removeAt(0) else left[0]) }
  }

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

  // ----- the last moment

  @Test fun anUndoTappedJustBeforeTheRingRingsAtOnce() {
    for (id in listOf(main, 1)) AlarmTestDevice().use {
      start(); skip(id)
      assertEquals(AlarmSkip.Undone.RINGS, AlarmScheduler.undoSkip(context, id, clock(first - 50, first + 2_000)))
      assertRings(first + 2_000, id)
      assertEquals(first + 2_000, ledger().armed.getValue(id).atMs)
    }
  }

  @Test fun anUndoThatWaitedWhileAnotherCallDroppedTheSkipStillRings() = device.use {
    start(); skip()
    var dropped = false
    val clock = {
      if (dropped) at(first + 10) else {
        dropped = true
        AlarmScheduler.recover(context) { at(first + 5) }
        at(first - 50)
      }
    }
    assertEquals(AlarmSkip.Undone.RINGS, AlarmScheduler.undoSkip(context, main, clock))
    assertRings(first + 10)
  }

  @Test fun anUndoAfterTheRingsTimeSaysSo() = device.use {
    start(); skip()
    assertEquals(AlarmSkip.Undone.TOO_LATE, AlarmScheduler.undoSkip(context, main, clock(first + 1)))
    assertRings(second)
  }

  @Test fun anUndoWithoutASkipLeavesTheAlarmAlone() = device.use {
    start()
    val armed = alarm()
    assertEquals(AlarmSkip.Undone.NOT_SKIPPED, AlarmScheduler.undoSkip(context, main))
    assertSame(armed, alarm())
  }

  @Test fun aSkipOvertakenByTheRingSaysSoAndLeavesItArmed() = device.use {
    start()
    val armed = alarm()
    assertEquals(AlarmSkip.Outcome.Refused(AlarmSkip.Refusal.TOO_LATE),
        AlarmScheduler.skipNext(context, MoreAlarms.Alarm(main, daily), first, clock(first - 50, first + 10)))
    assertSame(armed, alarm())
    assertTrue(stored().isEmpty())
  }

  @Test fun aRingDueWhileItWasBeingCancelledRingsAtOnce() = device.use {
    start()
    assertEquals(AlarmSkip.Outcome.Refused(AlarmSkip.Refusal.TOO_LATE),
        AlarmScheduler.skipNext(context, MoreAlarms.Alarm(main, daily), first, clock(first - 50, first - 1, first + 10)))
    assertRings(first + 10)
    assertTrue(stored().isEmpty())
  }

  @Test fun aSaveTheRingOvertakesRingsAtOnce() = device.use {
    start(); skip()
    AlarmScheduler.resaving(context, main, reschedule = { AlarmScheduler.recover(context) { at(first + 5) } },
        clock = clock(first - 50, first + 10)) { forget -> forget(); AlarmConfig.save(context, daily) }
    assertRings(first + 10)
  }

  @Test fun aRingArmedForNowSurvivesAWaitingRearmAndRingsOnce() = device.use {
    start(); skip(1)
    AlarmScheduler.undoSkip(context, 1, clock(first - 50, first + 2_000))
    AlarmScheduler.rescheduleMore(context, emptyMap(), clock(first + 2_005))
    assertRings(first + 2_005, 1)
    AlarmLedgerStore.edit(context) { it.ringStarted(1, "Work", at(first + 2_006)) } // delivered
    AlarmScheduler.rescheduleMore(context, emptyMap(), clock(first + 2_010))
    assertRings(second, 1)
  }

  @Test fun aRingNeverDeliveredIsNotArmedForEver() = device.use {
    start()
    AlarmScheduler.rescheduleMore(context, emptyMap(), clock(first + AlarmLedger.LATE_MS))
    assertRings(first + AlarmLedger.LATE_MS, 1)
    AlarmScheduler.rescheduleMore(context, emptyMap(), clock(first + AlarmLedger.LATE_MS + 1))
    assertRings(second, 1)
  }

  @Test fun aSecondCopyOfARingUnderWayIsDropped() = device.use {
    start()
    val due = System.currentTimeMillis() - 1
    deliver(1, dueMs = due); deliver(main, dueMs = due) // the main alarm cuts in
    val rung = effects.size
    deliver(1, dueMs = due); deliver(main, dueMs = due)
    assertEquals(rung, effects.size)
    assertEquals(main, AlarmRinging.current()!!.id)
    AlarmRinging.dismiss(context)
    val answered = effects.size
    deliver(1, dueMs = due)
    assertTrue("only while it still rings", effects.size > answered)
  }

  @Test fun aSavedAlarmThatRangBeforeAnotherCutInDoesNotRingAgain() = device.use {
    start(); skip()
    AlarmScheduler.resaving(context, main, clock = clock(first - 50, first + 10), reschedule = {
      AlarmLedgerStore.edit(context) { it.ringStarted(main, "Work", at(first + 1)).ringStarted(1, "Work", at(first + 2)) }
    }) { forget -> forget() }
    assertRings(second)
  }

  @Test fun aSkipSetByAClockThatRanAheadEndsWhenTheAlarmRings() = device.use {
    start()
    val ahead = at(System.currentTimeMillis() + 5 * 24 * 60 * 60_000L).copy(boot = boot + 7)
    AlarmSkipStore.save(context, AlarmSkip.of(main, daily, first + 5 * 24 * 60 * 60_000L, ahead))
    AlarmScheduler.reschedule(context)
    assertTrue("kept while the clock is in doubt", main in stored())
    deliver(main)
    assertTrue(stored().isEmpty())
  }

  // ----- restarts

  @Test fun aPowerCutThatLosesTheClockKeepsTheSkipForWhenItIsSet() = device.use {
    start(); skip()
    reboot()
    AlarmScheduler.recover(context) { at(60_000L) } // 1970
    assertRings(AlarmConfig.nextTrigger(daily, Calendar.getInstance().apply { timeInMillis = 60_000L })!!)
    assertTrue(main in stored())
    assertNull("not promised while in doubt",
        AlarmSkip.upcoming(MoreAlarms.Alarm(main, daily), stored()[main], at(60_000L)).skippedMs)
    AlarmScheduler.recover(context) // the network set the clock
    assertRings(second)
    assertTrue(ledger().missed.isEmpty())
  }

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
    ToolsAlarmEdits.setTime(context, daily.hour, daily.minute)
    assertRings(first)
    skip()
    ToolsAlarmEdits.setEnabled(context, true)
    assertRings(first)
    assertTrue(stored().isEmpty())
  }

  @Test fun theSkipIsForgottenBeforeTheAlarmIsWritten() = device.use {
    start(); skip()
    val order = mutableListOf<Boolean>()
    AlarmScheduler.resaving(context, main, reschedule = null) { forget -> forget(); order += main in stored() }
    assertEquals(listOf(false), order)
    assertRings(first)
  }

  @Test fun aSaveTheDiskRefusesRingsTheOldAlarm() = device.use {
    start(); skip(); skip(1)
    prefs(AlarmConfig.PREFS).failCommits = true
    prefs(MoreAlarms.PREFS).failCommits = true
    assertThrows(AlarmNotSavedException::class.java) { ToolsAlarmEdits.setTime(context, otherHour, daily.minute) }
    assertThrows(AlarmNotSavedException::class.java) {
      saveChangedAlarm(context, MoreAlarms.Alarm(1, daily), daily.copy(hour = otherHour))
    }
    assertRings(first); assertRings(first, 1)
  }

  @Test fun aChangeOfAnAlarmThatIsNoLongerThereLeavesTheSkip() = device.use {
    start(); skip(1)
    val gone = daily.copy(hour = otherHour, label = "Gone")
    assertEquals(MoreAlarms.Change.Different, saveChangedAlarm(context, MoreAlarms.Alarm(1, gone), gone.copy(minute = 1)))
    assertRings(second, 1)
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
    assertThrows(SkipNotForgottenException::class.java) { AlarmScheduler.undoSkip(context, main) }
    assertRings(first)
    // Its snooze rings before the restart; the ledger must still know what was armed.
    AlarmScheduler.snooze(context, main, "Work", 9)
    deliver(main, AlarmScheduler.ACTION_SNOOZE)
    AlarmRinging.dismiss(context)
    put(AlarmSkipStore.PREFS, AlarmSkipStore.KEY to onDisk)
    reboot()
    AlarmScheduler.recover(context)
    assertRings(first)
    assertTrue(stored().isEmpty())
  }

  @Test fun anUndoBothStoresRefuseRingsAndIsWrittenAtTheNextArming() = device.use {
    start(); skip()
    val skips = prefs(AlarmSkipStore.PREFS)
    skips.failCommits = true
    prefs(AlarmLedgerStore.PREFS).failCommits = true
    val told = assertThrows(SkipNotForgottenException::class.java) { AlarmScheduler.undoSkip(context, main) }
    assertTrue(told.message!!.contains("restart"))
    assertRings(first)
    skips.failCommits = false
    prefs(AlarmLedgerStore.PREFS).failCommits = false
    val commits = skips.commitCount
    AlarmScheduler.reschedule(context)
    assertEquals("written once, then left alone", commits + 1, skips.commitCount)
    assertTrue(stored().isEmpty())
    assertRings(first)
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
