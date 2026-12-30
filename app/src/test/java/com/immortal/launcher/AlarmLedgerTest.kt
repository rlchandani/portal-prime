/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The alarm memory's rules, with both clocks in hand: reboot, power cut, clock change, daylight saving. */
class AlarmLedgerTest {
  private val minute = 60_000L
  private val pacific = TimeZone.getTimeZone("America/Los_Angeles")
  private val seven = at(2027, 1, 5, 7, 0)
  private val spec = "7:0:"
  private val on = mapOf(0 to spec)

  private fun at(y: Int, m: Int, d: Int, h: Int, min: Int, zone: TimeZone = pacific): Long =
      Calendar.getInstance(zone).apply { clear(); set(y, m - 1, d, h, min, 0) }.timeInMillis

  private fun moment(wall: Long, elapsed: Long = 1_000_000L, boot: Int = 1) = AlarmLedger.Moment(wall, elapsed, boot)
  private fun armedAt(at: Long, now: AlarmLedger.Moment) = AlarmLedger().armedFor(0, "Work", spec, at, now)

  // ----- snooze

  @Test fun aSnoozeSurvivesARebootWithTheTimeThatIsLeft() {
    val l = AlarmLedger().snoozed(0, "Work", 9, moment(seven))
    val r = l.recovered(moment(seven + 4 * minute, elapsed = 30_000, boot = 2), on)
    assertEquals(mapOf(0 to 5 * minute), r.snoozeDelays)
    assertEquals(seven + 9 * minute, r.ledger.snoozes.getValue(0).atMs)
    assertTrue(r.ledger.missed.isEmpty())
  }

  @Test fun aSnoozeThatCameDueDuringTheRebootRingsAtOnce() {
    val l = AlarmLedger().snoozed(0, "Work", 9, moment(seven))
    assertEquals(mapOf(0 to 0L), l.recovered(moment(seven + 11 * minute, 30_000, 2), on).snoozeDelays)
  }

  @Test fun aSnoozeLongGoneIsReportedNotRung() {
    val l = AlarmLedger().snoozed(0, "Work", 9, moment(seven))
    val r = l.recovered(moment(seven + 60 * minute, 30_000, 2), on)
    assertTrue(r.snoozeDelays.isEmpty())
    assertTrue(r.ledger.snoozes.isEmpty())
    assertEquals(listOf(AlarmLedger.Missed(0, "Work", seven + 9 * minute)), r.ledger.missed)
  }

  @Test fun settingTheClockNeverMovesASnooze() {
    val l = AlarmLedger().snoozed(0, "Work", 9, moment(seven))
    for (jump in listOf(-3 * 60 * minute, 3 * 60 * minute)) {
      val now = moment(seven + jump + 2 * minute, 1_000_000L + 2 * minute)
      val r = l.recovered(now, on)
      assertEquals(mapOf(0 to 7 * minute), r.snoozeDelays)
      assertEquals("the shown time follows the clock", now.wallMs + 7 * minute, r.ledger.snoozes.getValue(0).atMs)
    }
  }

  @Test fun aSnoozeOverADaylightSavingChangeStillLastsNineMinutes() {
    for (start in listOf(at(2027, 3, 14, 1, 55), at(2027, 11, 7, 1, 55))) {
      val r = AlarmLedger().snoozed(0, "Work", 9, moment(start)).recovered(moment(start + 6 * minute, 30_000, 2), on)
      assertEquals(mapOf(0 to 3 * minute), r.snoozeDelays)
    }
  }

  @Test fun aPortalThatForgotTheTimeRingsWithinTheSnoozeThenCorrectsItself() {
    val l = AlarmLedger().snoozed(0, "Work", 9, moment(seven))
    val lost = l.recovered(moment(0L, 30_000, 2), on)
    assertEquals(mapOf(0 to 9 * minute), lost.snoozeDelays)
    val again = lost.ledger.recovered(moment(minute, 30_000 + minute, 2), on)
    assertEquals("another app start doesn't push it back", mapOf(0 to 8 * minute), again.snoozeDelays)
    val fixed = again.ledger.recovered(moment(seven + 7 * minute, 30_000 + 2 * minute, 2), on)
    assertEquals(mapOf(0 to 2 * minute), fixed.snoozeDelays)
  }

  @Test fun recoveringTwiceChangesNothingMore() {
    val now = moment(seven + 4 * minute, 30_000, 2)
    val once = AlarmLedger().snoozed(0, "Work", 9, moment(seven)).recovered(now, on)
    assertEquals(once, once.ledger.recovered(now, on))
  }

  // ----- the alarms themselves

  @Test fun anAlarmDueDuringAShortOutageRingsWhenThePortalIsBack() {
    // Power off 06:55, due 07:00, app up 07:01.
    val l = armedAt(seven, moment(seven - 5 * minute))
    for (late in listOf(1L, 10L)) {
      val r = l.recovered(moment(seven + late * minute, 30_000, 2), on)
      assertEquals("$late min late", setOf(0), r.late)
      assertTrue(r.ledger.missed.isEmpty())
    }
  }

  @Test fun anAlarmDueDuringALongOutageIsReportedAndNotRung() {
    val r = armedAt(seven, moment(seven - 60 * minute)).recovered(moment(seven + 11 * minute, 30_000, 2), on)
    assertEquals(listOf(AlarmLedger.Missed(0, "Work", seven)), r.ledger.missed)
    assertTrue(r.late.isEmpty())
  }

  @Test fun reArmingBeforeTheCheckCannotHideAnAlarmThatCameDue() {
    val l = armedAt(seven, moment(seven - 60 * minute))
    val later = moment(seven + 30 * minute, 30_000, 2)
    assertEquals(seven, l.armedFor(0, "Work", spec, seven + 24 * 60 * minute, later).armed.getValue(0).atMs)
    assertTrue("a delivered one is settled", l.delivered(0).recovered(later, on).ledger.missed.isEmpty())
  }

  @Test fun bothAlarmsAreReportedWhenTheSecondCutsInAndNobodyAnswers() {
    val l = AlarmLedger().ringStarted(0, "Work", moment(seven)).ringStarted(1, "Gym", moment(seven + minute))
    assertEquals(l, AlarmLedgerCodec.decode(AlarmLedgerCodec.encode(l)))
    assertEquals(listOf("Work", "Gym"), l.ringUnanswered(1, "Gym", moment(seven + 11 * minute)).missed.map { it.label })
    assertTrue("answering the second answers both", l.ringAnswered().missed.isEmpty())
    val cut = l.recovered(moment(seven + 60 * minute, 30_000, 2), on).ledger
    assertEquals(listOf("Work", "Gym"), cut.missed.map { it.label })
  }

  @Test fun aSunriseDueWhileThePortalWasOffIsReported() {
    val sun = SunriseConfig.Config(true, 7, 0, 20, true, emptySet())
    val id = WakeLightState.LEDGER_ID
    val l = AlarmLedger().armedFor(id, WakeLightState.LABEL, AlarmLedger.spec(sun), seven, moment(seven - 60 * minute))
    val specs = mapOf(id to AlarmLedger.spec(sun))
    assertEquals("Sunrise alarm", l.recovered(moment(seven + 60 * minute, 1, 2), specs).ledger.missed.single().label)
    assertEquals(setOf(id), l.recovered(moment(seven + 2 * minute, 1, 2), specs).late)
    assertTrue(l.recovered(moment(seven + 60 * minute, 1, 2), emptyMap()).ledger.missed.isEmpty())
  }

  // ----- overdue deliveries

  @Test fun anAlarmMeantForLongAgoIsTooLate() {
    fun now(ms: Long) = Calendar.getInstance(pacific).apply { timeInMillis = ms }
    assertFalse(AlarmLateness.tooLate(seven, 7, 0, now(seven)))
    assertFalse(AlarmLateness.tooLate(seven, 7, 0, now(seven + 10 * minute)))
    assertTrue(AlarmLateness.tooLate(seven, 7, 0, now(seven + 10 * minute + 1)))
    assertTrue("armed while the clock said 1970", AlarmLateness.tooLate(8 * 60 * minute, 7, 0, now(at(2027, 1, 5, 22, 5))))
    assertFalse("the clock was set back a little", AlarmLateness.tooLate(seven, 7, 0, now(seven - 5_000)))
  }

  @Test fun anAlarmArmedByTheOlderVersionIsJudgedByItsTimeOfDay() {
    fun now(h: Int, m: Int, d: Int = 5) = Calendar.getInstance(pacific).apply { timeInMillis = at(2027, 1, d, h, m) }
    assertFalse(AlarmLateness.tooLate(0L, 7, 0, now(7, 0)))
    assertFalse(AlarmLateness.tooLate(0L, 7, 0, now(7, 9)))
    assertTrue(AlarmLateness.tooLate(0L, 7, 0, now(22, 5)))
    assertFalse("across midnight", AlarmLateness.tooLate(0L, 23, 58, now(0, 3, 6)))
  }

  @Test fun anAlarmStillAheadAfterARebootIsNotMissed() {
    val r = armedAt(seven, moment(seven - 60 * minute)).recovered(moment(seven - minute, 30_000, 2), on)
    assertTrue(r.ledger.missed.isEmpty() && r.late.isEmpty())
  }

  @Test fun anAlarmTurnedOffOrMovedMeanwhileIsNotMissed() {
    val l = armedAt(seven, moment(seven - 60 * minute))
    assertTrue(l.recovered(moment(seven + minute, 30_000, 2), emptyMap()).ledger.missed.isEmpty())
    assertTrue(l.recovered(moment(seven + minute, 30_000, 2), mapOf(0 to "8:0:")).ledger.missed.isEmpty())
  }

  @Test fun aClockSetPastAnAlarmRingsItWhenRecentElseReportsIt() {
    val l = armedAt(seven, moment(seven - minute))
    assertEquals(setOf(0), l.recovered(moment(seven + 5 * minute), on).late)
    val far = l.recovered(moment(seven + 5 * 60 * minute), on)
    assertTrue(far.late.isEmpty())
    assertEquals(seven, far.ledger.missed.single().atMs)
  }

  @Test fun aPowerCutThatLosesTheClockReportsTheMissedAlarmOnceTheTimeIsKnown() {
    val before = armedAt(seven, moment(seven - 60 * minute))
    val epoch = moment(minute, 30_000, 2)
    // The first start arms from a 1970 clock; the real due time must not be forgotten.
    val lost = before.recovered(epoch, on).ledger.armedFor(0, "Work", spec, 24 * 60 * minute, epoch)
    assertEquals(seven, lost.armed.getValue(0).atMs)
    val r = lost.recovered(moment(seven + 15 * 60 * minute, 60_000, 2), on)
    assertEquals(seven, r.ledger.missed.single().atMs)
    assertTrue("not at ten at night", r.late.isEmpty())
  }

  @Test fun aRingTakesBackAMissedNoteForTheSameAlarm() {
    val l = AlarmLedger(missed = listOf(AlarmLedger.Missed(0, "Work", seven), AlarmLedger.Missed(1, "Gym", seven)))
    assertEquals(listOf(1), l.ringStarted(0, "Work", moment(seven + 1)).missed.map { it.id })
  }

  @Test fun aRingCutShortCarriesOnBrieflyElseCountsAsMissed() {
    val l = AlarmLedger().ringStarted(0, "Work", moment(seven))
    val soon = l.recovered(moment(seven + minute, 30_000, 2), on)
    assertEquals(mapOf(0 to 0L), soon.snoozeDelays)
    val resumed = soon.ledger.ringStarted(0, "Work", moment(seven + minute + 1, 40_000, 2))
    assertEquals("a crashing ring can't restart its own clock", seven, resumed.ringing!!.sinceMs)
    val late = l.recovered(moment(seven + 20 * minute, 30_000, 2), on)
    assertTrue(late.snoozeDelays.isEmpty())
    assertEquals(seven, late.ledger.missed.single().atMs)
  }

  @Test fun missedAlarmsShowForADayAndOnlyTheLatestFewAreKept() {
    var l = AlarmLedger()
    repeat(8) { l = l.withMissed(AlarmLedger.Missed(0, "A$it", seven + it)) }
    assertEquals(AlarmLedger.MAX_MISSED, l.missed.size)
    assertEquals("A7", l.recentMissed(seven + minute).first().label)
    assertTrue(l.recentMissed(seven + AlarmLedger.MISSED_SHOWN_MS + minute).isEmpty())
    assertTrue(l.missedSeen().missed.isEmpty())
  }

  @Test fun theLedgerSurvivesSavingAndDamage() {
    val l = armedAt(seven, moment(seven - minute)).snoozed(2, "Gym", 9, moment(seven))
        .ringStarted(1, "Tea", moment(seven)).withMissed(AlarmLedger.Missed(3, "Nap", seven))
        .turnedOff(4).turnedOff(-1).lightWaits(AlarmLedger.Missed(-1, "Sunrise alarm", seven))
    assertEquals(setOf(4, -1), l.keptOff)
    assertEquals(l, AlarmLedgerCodec.decode(AlarmLedgerCodec.encode(l)))
    assertEquals(AlarmLedger(), AlarmLedgerCodec.decode(null))
    assertEquals(AlarmLedger(), AlarmLedgerCodec.decode("{not json"))
    val damaged = """{"snoozes":[{"id":1},{"id":2,"label":"Gym","minutes":9,"at":5,"elapsedAt":6,"elapsedSet":1,"boot":1}]}"""
    assertEquals(setOf(2), AlarmLedgerCodec.decode(damaged).snoozes.keys)
  }

  @Test fun anArmedEntryGivesBackExactlyItsAlarmOrNothing() {
    fun back(spec: String) = AlarmLedger.config(AlarmLedger.Armed(1, "Gym", seven, spec, seven - minute))
    for (days in listOf(emptySet(), setOf(1), setOf(2, 3, 4, 5, 6), setOf(1, 2, 3, 4, 5, 6, 7))) for (time in listOf(0 to 0, 23 to 59)) {
      val alarm = AlarmConfig.Config(true, time.first, time.second, "Gym", days)
      assertEquals(alarm, back(AlarmLedger.spec(alarm)))
    }
    for (damaged in listOf("", "7:0", "x:0:", "24:0:", "-1:0:", "7:60:", "07:0:", "7:0:0", "7:0:8", "7:0:2,", "7:0:3,2", "7:0:2,2", "7:0:2:3"))
      assertNull(damaged, back(damaged))
  }

  @Test fun aDoubtedAlarmIsNotGivenBackUntilItIsArmedAgain() {
    val now = moment(seven - 60 * minute)
    val l = armedAt(seven, now).armedFor(1, "Gym", spec, seven, now).doubted(0..0)
    assertEquals(l, AlarmLedgerCodec.decode(AlarmLedgerCodec.encode(l)))
    assertNull(AlarmLedger.config(l.armed.getValue(0)))
    assertEquals("Gym", AlarmLedger.config(l.armed.getValue(1))!!.label)
    assertEquals("Work", AlarmLedger.config(l.armedFor(0, "Work", spec, seven, now).armed.getValue(0))!!.label)
  }

  // ----- updates keep away from alarms

  @Test fun anUpdateWaitsForAnythingWithinAQuarterHour() {
    val off = AlarmConfig.Config(false, 7, 0, "Work", emptySet())
    val noSun = SunriseConfig.Config(false, 7, 0, 20, true, emptySet())
    fun near(now: Long, alarm: AlarmConfig.Config = off, sun: SunriseConfig.Config = noSun, l: AlarmLedger = AlarmLedger()) =
        AlarmWatch.near(listOf(alarm), sun, l, now, OtaConstants.ALARM_GUARD_MS, pacific)
    assertFalse(near(seven))
    assertTrue(near(seven - 15 * minute, off.copy(enabled = true)))
    assertFalse(near(seven - 16 * minute, off.copy(enabled = true)))
    assertTrue(near(seven - 5 * minute, sun = noSun.copy(enabled = true)))
    assertTrue(near(seven, l = AlarmLedger().snoozed(0, "Work", 9, moment(seven))))
    assertTrue(near(seven, l = AlarmLedger().ringStarted(0, "Work", moment(seven))))
  }

  @Test fun noRecordMeansNothingToCancel() {
    assertNull(AlarmLedger().withoutSnooze(3).snoozes[3])
  }
}
