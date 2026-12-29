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

  // ----- a skipped ring

  private val daily = alarm(0, true, 7, days = (1..7).toSet())
  private fun at(day: Int, hour: Int, minute: Int = 0) =
      Calendar.getInstance(zone).apply { clear(); set(2027, 0, day, hour, minute, 0) }.timeInMillis
  private val skipping = AlarmSkip.Upcoming(daily, skippedMs = at(5, 7), nextMs = at(6, 7))
  private fun light(hour: Int, minute: Int, days: Set<Int> = (1..7).toSet(), on: Boolean = true,
      chime: Boolean = false) =
      SunriseConfig.Config(on, hour, minute, 20, chime, days)

  @Test fun everyLineNamesTheRingAfterASkippedOne() {
    val f = facts(daily).copy(upcoming = listOf(skipping))
    assertEquals("Next: Wed 6 Jan, 07:00", AlarmWords.next(f))
    assertEquals("07:00 · Repeating", AlarmWords.tile(f))
    assertEquals("Skipped Tue 07:00", AlarmWords.skipped(f, skipping))
    assertEquals("Skipped Tue 7:00 AM", AlarmWords.skipped(f.copy(use24 = false), skipping))
    assertNull(AlarmWords.skipped(f, AlarmSkip.plain(daily, now, zone)))
  }

  @Test fun theSunriseLightIsNamedOnlyWhenItBelongsToTheSkippedRing() {
    fun line(sunrise: SunriseConfig.Config?, alarm: AlarmSkip.Upcoming = skipping) =
        AlarmWords.sunriseStays(facts(daily).copy(sunrise = sunrise), alarm)
    assertEquals("The sunrise light still comes on at 06:40", line(light(6, 40)))
    assertEquals("The sunrise light still comes on at 06:40, with a chime at the end", line(light(6, 40, chime = true)))
    assertEquals("The sunrise light still comes on at 06:00", line(light(6, 0)))
    assertEquals("The sunrise light still comes on at 07:00", line(light(7, 0)))
    assertNull("started already", line(light(4, 50)))
    assertNull("too early to be for this ring", line(light(5, 59)))
    assertNull("after it", line(light(7, 1)))
    assertNull("not on Tuesdays", line(light(6, 40, days = setOf(Calendar.WEDNESDAY))))
    assertNull(line(light(6, 40, on = false)))
    assertNull(line(null))
    assertNull(line(light(6, 40), AlarmSkip.plain(daily, now, zone)))
    val friday = AlarmSkip.Upcoming(daily, skippedMs = at(8, 7), nextMs = at(15, 7))
    assertEquals("The sunrise light still comes on at 06:40", line(light(6, 40), friday))
    assertNull("a one-time light comes on today, not on Friday", line(light(6, 40, days = emptySet()), friday))
  }

  @Test fun aScreenUsesASkipOnlyForTheAlarmItWasReadWithAndUntilItsTime() {
    val f = facts(daily).copy(upcoming = listOf(skipping))
    assertEquals(skipping, AlarmWords.upcoming(listOf(daily), f, now).single())
    val edited = daily.copy(config = daily.config.copy(minute = 30))
    assertNull(AlarmWords.upcoming(listOf(edited), f, now).single().skippedMs)
    assertNull(AlarmWords.upcoming(listOf(daily), f, at(5, 7)).single().skippedMs)
    assertNull(AlarmWords.upcoming(listOf(daily), null, now).single().skippedMs)
  }

  @Test fun aWeekdayAloneIsNotEnoughAWeekAway() {
    fun needs(skippedMs: Long?, nextMs: Long?) = AlarmSkip.Upcoming(daily, skippedMs, nextMs).needsDate(now, zone)
    assertEquals(true, needs(at(5, 7), at(12, 7)))
    assertEquals(false, needs(at(5, 7), at(11, 7)))
    assertEquals("as before when nothing is skipped", false, needs(null, at(12, 7)))
    assertEquals(false, needs(at(5, 7), null))
  }
}
