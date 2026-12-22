/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Settings, the sidebar, Tools and Home say what will ring, in the household's own clock format. */
class AlarmWordsTest {
  private val zone = TimeZone.getTimeZone("America/Los_Angeles")
  /** Tuesday 5 January 2027, 05:00. */
  private val now = Calendar.getInstance(zone).apply { clear(); set(2027, 0, 5, 5, 0, 0) }.timeInMillis
  private fun alarm(id: Int, on: Boolean, hour: Int, minute: Int = 0, label: String = "Alarm", days: Set<Int> = emptySet()) =
      MoreAlarms.Alarm(id, AlarmConfig.Config(on, hour, minute, label, days))
  private fun facts(vararg alarms: MoreAlarms.Alarm, ledger: AlarmLedger = AlarmLedger(), use24: Boolean = true) =
      AlarmWords.Facts(alarms.toList(), ledger, now, use24, zone, Locale.US)
  private val snoozed = AlarmLedger(snoozes = mapOf(0 to AlarmLedger.Snooze(0, "Alarm", 9, now + 9 * 60_000L, 0, 0, 1)))

  @Test fun theMainAlarmOffIsNotNoAlarmWhenAnotherIsArmed() {
    val f = facts(alarm(0, false, 7), alarm(1, true, 6, label = "Gym"))
    assertEquals("Next: Tue 5 Jan, 06:00 · Gym", AlarmWords.next(f))
    assertEquals("Also on: 06:00 once. Change them in Tools › Alarm.", AlarmWords.others(f))
    assertEquals(6 * 60, AlarmWords.nextMinuteOfDay(f))
    assertEquals("06:00 · Once", AlarmWords.tile(f))
  }

  @Test fun offIsSaidOnlyWhenNothingWillRing() {
    val f = facts(alarm(0, false, 7), alarm(1, false, 6))
    assertEquals("No alarm is on.", AlarmWords.next(f))
    assertEquals("Off", AlarmWords.tile(f))
    assertNull(AlarmWords.nextMinuteOfDay(f)); assertNull(AlarmWords.others(f)); assertNull(AlarmWords.snoozed(f))
  }

  @Test fun aSnoozeIsShownEverywhereThoughItsAlarmIsOff() {
    val f = facts(alarm(0, false, 7), ledger = snoozed)
    assertEquals("Snoozed until 05:09", AlarmWords.snoozed(f))
    assertEquals("Snoozed until 05:09", AlarmWords.tile(f))
    assertEquals(5 * 60 + 9, AlarmWords.nextMinuteOfDay(f))
  }

  @Test fun aMissedAlarmNamesItsDay() {
    fun missed(ago: Long) = AlarmWords.missed(facts(ledger = AlarmLedger(missed = listOf(AlarmLedger.Missed(0, "A", now - ago)))))
    assertEquals("Missed alarm: today at 04:58", missed(2 * 60_000L))
    assertEquals("Missed alarm: yesterday at 07:00", missed(22 * 60 * 60_000L))
    assertNull(missed(25 * 60 * 60_000L))
  }

  @Test fun theTwelveHourClockIsUsedWhenChosen() {
    assertEquals("Next: Tue 5 Jan, 7:05 AM", AlarmWords.next(facts(alarm(0, true, 7, 5), use24 = false)))
    assertEquals("12:00 AM", AlarmWords.time(0, 0, false))
    assertEquals("12:30 PM", AlarmWords.time(12, 30, false))
    assertEquals("10:00 PM", clockLabel(22 * 60, use24 = false))
    assertEquals("22:00", clockLabel(22 * 60))
  }
}
