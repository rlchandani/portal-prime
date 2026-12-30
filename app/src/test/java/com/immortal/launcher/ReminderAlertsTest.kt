/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.ReminderFixtures.NOW
import com.immortal.launcher.ReminderFixtures.maya
import com.immortal.launcher.ReminderFixtures.reminder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the due reminders of a running Portal are announced. They belong to a person who isn't there, so none makes a
 * sound here.
 */
class ReminderAlertsTest {
  private val rig = ReminderAlertsRig()
  private val milk = reminder("rmilk0001", "Pick up milk", maya, due = NOW + 20 * MINUTE)
  private val swim = reminder("rswim0001", "Swim bag", maya, due = NOW + 20 * MINUTE)

  private fun shownLines(): List<String> = rig.log.filter { "reminder shown" in it }
  private fun moment(r: Reminder): ReminderMoment = checkNotNull(ReminderMoment.of(r))

  @Test fun awakeItComesOnTime() = rig.use {
    save(milk)
    start()
    pass(60 * MINUTE)
    assertEquals(listOf(NOW + 20 * MINUTE to moment(milk)), announced)
    val line = shownLines().single()
    assertTrue(line, "planned_ms=${milk.dueMs} shown_ms=${milk.dueMs} late_ms=0 waited=false screen_on=true doze=false slept_ms=0" in line)
  }

  @Test fun theLogTellsHowLateItCameAndWhetherThePortalSlept() = rig.use {
    save(milk)
    start()
    screenOn = false
    doze = true
    asleep(23 * MINUTE)
    pass(5 * MINUTE)
    val line = shownLines().single()
    val late = announced.single().first - checkNotNull(milk.dueMs)
    assertTrue(line, late > 0L && "late_ms=$late waited=false screen_on=false doze=true slept_ms=${23 * MINUTE}" in line)
  }

  @Test fun oneThatWaitedBehindAnotherSaysSo() = rig.use {
    save(milk, swim)
    start()
    pass(20 * MINUTE)
    ReminderAlerts.dismiss(checkNotNull(ReminderAlerts.alert.value))
    pass(MINUTE)
    assertEquals(listOf(false, true), shownLines().map { "waited=true" in it })
  }

  @Test fun theLogNeverHasWhatAReminderSaysOrWhose() = rig.use {
    save(milk, swim)
    start()
    pass(60 * MINUTE)
    assertEquals(2, shownLines().size)
    for (words in listOf("milk", "Swim", maya.name, maya.id)) assertTrue(words, log.none { words in it })
  }

  @Test fun oneTheClockJumpedOverComesAtOnce() = rig.use {
    save(milk)
    start()
    clockJumps(21 * MINUTE)
    assertEquals(listOf(NOW + 21 * MINUTE to moment(milk)), announced)
  }

  @Test fun withTheClockSetBackItIsNotAnnouncedASecondTime() = rig.use {
    save(milk)
    start()
    pass(20 * MINUTE)
    clockJumps(-60 * MINUTE)
    pass(3 * 60 * MINUTE)
    assertEquals(1, announced.size)
  }

  private companion object {
    const val MINUTE = 60_000L
  }
}
