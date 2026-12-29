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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which single ring a skip silences, with both clocks and the zone in hand. When in doubt it rings. */
class AlarmSkipTest {
  private val minute = 60_000L
  private val hour = 60 * minute
  private val pacific = TimeZone.getTimeZone("America/Los_Angeles")
  private val seven = AlarmConfig.Config(true, 7, 0, "Work", AlarmDays.EVERY_DAY)

  private fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0, zone: TimeZone = pacific): Long =
      Calendar.getInstance(zone).apply { clear(); set(y, m - 1, d, h, min, 0) }.timeInMillis

  private fun moment(wall: Long, elapsed: Long = 1_000_000L, boot: Int = 1) = AlarmLedger.Moment(wall, elapsed, boot)
  private fun plain(c: AlarmConfig.Config, wall: Long, zone: TimeZone = pacific): Long =
      AlarmConfig.nextTrigger(c, Calendar.getInstance(zone).apply { timeInMillis = wall })!!

  /** [c]'s next ring after [wall], skipped at [wall]. */
  private fun skipped(c: AlarmConfig.Config, wall: Long) = AlarmSkip.of(0, c, plain(c, wall), moment(wall))
  private fun next(c: AlarmConfig.Config, s: AlarmSkip?, now: AlarmLedger.Moment, zone: TimeZone = pacific) =
      AlarmSkip.nextRing(c, s, now, zone)

  // Monday evening, 4 January 2027; Tuesday's 7:00 is next.
  private val evening = at(2027, 1, 4, 20)
  private val tuesday = at(2027, 1, 5, 7)
  private val wednesday = at(2027, 1, 6, 7)

  // ----- which ring comes next

  @Test fun withoutASkipTheNextRingIsThePlainOne() {
    for (c in listOf(seven, seven.copy(days = emptySet()), seven.copy(enabled = false)))
      assertEquals(AlarmConfig.nextTrigger(c, Calendar.getInstance(pacific).apply { timeInMillis = evening }),
          next(c, null, moment(evening)))
  }

  @Test fun oneRingIsSkippedAndTheAlarmComesBackByItself() {
    val s = skipped(seven, evening)
    assertEquals(tuesday, s.atMs)
    assertEquals(wednesday, next(seven, s, moment(evening)))
    assertFalse("over at its own minute", s.isNext(seven, moment(tuesday), pacific))
    assertEquals(wednesday, next(seven, s, moment(tuesday)))
    assertEquals(at(2027, 1, 7, 7), next(seven, s, moment(wednesday)))
  }

  @Test fun theLastWeekdayOfAPatternIsFollowedByTheFirst() {
    val weekdays = seven.copy(days = AlarmDays.WEEKDAYS)
    val thursday = at(2027, 1, 7, 20)
    assertEquals(at(2027, 1, 11, 7), next(weekdays, skipped(weekdays, thursday), moment(thursday)))
    val fridays = seven.copy(days = setOf(Calendar.FRIDAY))
    assertEquals(at(2027, 1, 15, 7), next(fridays, skipped(fridays, thursday), moment(thursday)))
  }

  @Test fun theHourLostInSpringSkipsOneRingOnly() {
    val saturday = at(2026, 3, 7, 20)
    assertEquals(at(2026, 3, 9, 7), next(seven, skipped(seven, saturday), moment(saturday)))
    // 2:30 does not exist on Sunday: that day's ring is at 3:30.
    val gap = seven.copy(hour = 2, minute = 30)
    val s = skipped(gap, saturday)
    assertEquals(at(2026, 3, 8, 3, 30), s.atMs)
    assertEquals(at(2026, 3, 9, 2, 30), next(gap, s, moment(saturday)))
  }

  @Test fun theHourRepeatedInAutumnSkipsOneRingOnly() {
    val saturday = at(2026, 10, 31, 20)
    assertEquals(at(2026, 11, 2, 7), next(seven, skipped(seven, saturday), moment(saturday)))
    val twice = seven.copy(hour = 1, minute = 30)
    val s = skipped(twice, saturday)
    val soon = s.atMs - 30 * minute
    assertTrue(s.isNext(twice, moment(soon, 1_000_000L + soon - saturday), pacific))
    assertEquals(at(2026, 11, 2, 1, 30), next(twice, s, moment(saturday)))
    assertEquals(at(2026, 11, 2, 1, 30), next(twice, s, moment(s.atMs + 45 * minute)))
  }

  // ----- what ends a skip

  @Test fun anEditedOrSwitchedOffAlarmIsNotSkipped() {
    val s = skipped(seven, evening)
    val changed = listOf(seven.copy(minute = 1), seven.copy(hour = 8), seven.copy(days = seven.days - Calendar.SUNDAY),
        seven.copy(days = emptySet()), seven.copy(enabled = false))
    for (c in changed) assertFalse("$c", s.isNext(c, moment(evening), pacific))
    assertEquals(at(2027, 1, 5, 8), next(seven.copy(hour = 8), s, moment(evening)))
  }

  @Test fun anotherTimeZoneEndsIt() {
    val s = skipped(seven, evening)
    val newYork = TimeZone.getTimeZone("America/New_York")
    assertFalse(s.isNext(seven, moment(evening), newYork))
    assertEquals(at(2027, 1, 5, 7, zone = newYork), next(seven, s, moment(evening), newYork))
  }

  @Test fun aClockPutBackPastAnEarlierRingEndsIt() {
    val sunday = at(2027, 1, 3, 20)
    assertEquals(at(2027, 1, 4, 7), next(seven, skipped(seven, evening), moment(sunday)))
  }

  @Test fun aSmallClockChangeKeepsIt() {
    val s = skipped(seven, evening)
    for (jump in listOf(-2 * hour, 2 * hour)) assertEquals(wednesday, next(seven, s, moment(evening + jump)))
  }

  @Test fun aClockPutForwardPastItEndsIt() {
    val s = skipped(seven, evening)
    assertFalse(s.isNext(seven, moment(tuesday + minute), pacific))
    assertEquals(wednesday, next(seven, s, moment(tuesday + minute)))
  }

  @Test fun aPassedSkipStaysPassedWhenTheClockIsPutBack() {
    val s = skipped(seven, evening)
    val twelveHoursOn = 1_000_000L + 12 * hour
    assertEquals("it rings", tuesday, next(seven, s, moment(tuesday - 30 * minute, twelveHoursOn)))
  }

  @Test fun aRestartKeepsItAndMeasuresItAgain() {
    val s = skipped(seven, evening)
    val booted = moment(evening + hour, elapsed = 30_000L, boot = 2)
    assertEquals(wednesday, next(seven, s, booted))
    val again = s.anchored(booted)
    assertEquals(30_000L + 10 * hour, again.elapsedAtMs)
    assertEquals(2, again.boot)
    assertFalse(again.isNext(seven, moment(tuesday - hour, 30_000L + 11 * hour, 2), pacific))
  }

  @Test fun aClockLostInAPowerCutKeepsItButRingsUntilTheClockIsSet() {
    val s = skipped(seven, evening)
    val unset = moment(60_000L, elapsed = 20_000L, boot = 2) // 1970
    assertFalse(s.isNext(seven, unset, pacific))
    assertTrue(s.undecided(seven, unset))
    assertEquals(plain(seven, unset.wallMs), next(seven, s, unset))
    assertFalse("edited meanwhile", s.undecided(seven.copy(hour = 8), unset))
    val set = moment(evening + hour, elapsed = 50_000L, boot = 2)
    assertFalse(s.undecided(seven, set))
    assertEquals(wednesday, next(seven, s, set))
  }

  @Test fun aClockHoursBehindThatIsNeverSetRingsAtTheSkippedTime() {
    val s = skipped(seven, evening)
    // This boot seems to have begun at 18:00, two hours before the skip: impossible, however long it has run.
    for (up in listOf(1 * hour, 12 * hour)) {
      val now = moment(tuesday - 13 * hour + up, elapsed = up, boot = 2)
      assertTrue(s.undecided(seven, now))
      assertEquals(tuesday, next(seven, s, now))
    }
  }

  @Test fun nothingIsMeasuredAgainWhileTheClocksAgree() {
    val s = skipped(seven, evening)
    assertSame(s, s.anchored(moment(evening + hour, 1_000_000L + hour)))
    assertEquals(1_000_000L + 9 * hour, s.anchored(moment(evening + 2 * hour)).elapsedAtMs)
  }

  // ----- what may be skipped

  @Test fun onlyTheRingOnScreenOfARepeatingAlarmMayBeSkipped() {
    fun why(saved: AlarmConfig.Config?, shown: AlarmConfig.Config, atMs: Long = tuesday, wall: Long = evening) =
        AlarmSkip.refusal(saved, shown, atMs, moment(wall), pacific)
    assertNull(why(seven, seven))
    val once = seven.copy(days = emptySet())
    assertEquals(AlarmSkip.Refusal.ONE_TIME, why(once, once))
    assertEquals(AlarmSkip.Refusal.OFF, seven.copy(enabled = false).let { why(it, it) })
    assertEquals("removed", AlarmSkip.Refusal.CHANGED, why(null, seven))
    assertEquals("edited", AlarmSkip.Refusal.CHANGED, why(seven.copy(hour = 8), seven))
    assertEquals("two rings on", AlarmSkip.Refusal.CHANGED, why(seven, seven, wednesday))
    assertEquals("rang while it was on screen", AlarmSkip.Refusal.CHANGED, why(seven, seven, tuesday, tuesday))
  }

  @Test fun theScreensAreToldWhatIsSkippedAndWhatRings() {
    val alarm = MoreAlarms.Alarm(0, seven)
    val s = skipped(seven, evening)
    assertEquals(AlarmSkip.Upcoming(alarm, tuesday, wednesday), AlarmSkip.upcoming(alarm, s, moment(evening), pacific))
    assertEquals(AlarmSkip.Upcoming(alarm, null, tuesday), AlarmSkip.upcoming(alarm, null, moment(evening), pacific))
    assertEquals(AlarmSkip.Upcoming(alarm, null, wednesday), AlarmSkip.upcoming(alarm, s, moment(tuesday), pacific))
  }

  // ----- on disk

  @Test fun skipsAreReadBackAsWritten() {
    val skips = listOf(skipped(seven, evening), skipped(seven, evening).copy(id = 3))
    assertEquals(skips.associateBy { it.id }, AlarmSkipCodec.decode(AlarmSkipCodec.encode(skips)))
    assertTrue(AlarmSkipCodec.decode(null).isEmpty())
  }

  @Test fun anyDamageIsAnErrorNotAGuess() {
    val good = AlarmSkipCodec.encode(listOf(skipped(seven, evening)))
    val damaged = listOf("", "[", "{}", "[1]", good.replace("\"at\"", "\"a\""), good.replace("\"id\":0", "\"id\":9"),
        good.dropLast(1) + ",{}]", good.dropLast(1) + "," + good.drop(1))
    for (raw in damaged) assertThrows(raw, Exception::class.java) { AlarmSkipCodec.decode(raw) }
  }

  // ----- the ledger

  @Test fun aSkippedRingIsNeitherLateNorMissedAndTheFollowingOneIs() {
    val spec = AlarmLedger.spec(seven)
    val on = mapOf(0 to spec)
    val l = AlarmLedger().armedFor(0, "Work", spec, tuesday, moment(evening)).withoutComing(0, moment(evening))
        .armedFor(0, "Work", spec, wednesday, moment(evening))
    for (after in listOf(5 * minute, 2 * hour)) {
      val r = l.recovered(moment(tuesday + after, 30_000L, 2), on)
      assertTrue(r.late.isEmpty() && r.ledger.missed.isEmpty())
    }
    assertEquals(setOf(0), l.recovered(moment(wednesday + 5 * minute, 30_000L, 2), on).late)
    assertEquals(wednesday, l.recovered(moment(wednesday + 2 * hour, 30_000L, 2), on).ledger.missed.single().atMs)
  }

  @Test fun aSnoozeThatRingsLeavesTheAlarmsOwnNextTime() {
    val l = AlarmLedger().armedFor(0, "Work", "7:0:", tuesday, moment(evening)).snoozed(0, "Work", 9, moment(evening))
    assertEquals(tuesday, l.ringStarted(0, "Work", moment(evening + 9 * minute)).armed.getValue(0).atMs)
    assertTrue("the alarm itself is used up", l.ringStarted(0, "Work", moment(tuesday)).armed.isEmpty())
  }

  @Test fun aRingAlreadyDueIsNotForgotten() {
    val l = AlarmLedger().armedFor(0, "Work", "7:0:", tuesday, moment(evening))
    assertSame(l, l.withoutComing(0, moment(tuesday)))
    assertSame(l, l.withoutComing(1, moment(evening)))
  }
}
