/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoutineFixtures.MON
import com.immortal.launcher.RoutineFixtures.at
import com.immortal.launcher.RoutineFixtures.bedtime
import com.immortal.launcher.RoutineFixtures.doc
import com.immortal.launcher.RoutineFixtures.morning
import org.junit.Assert.*
import org.junit.Test

class RoutineScheduleTest {
  private val wed = MON + 2

  @Test fun skipReasons() {
    val r = morning().copy(skips = listOf(wed))
    assertNull(RoutineSchedule.skipReason(r, MON))
    assertEquals(RoutineSchedule.Skip.DAY, RoutineSchedule.skipReason(r, MON + 5))
    assertEquals(RoutineSchedule.Skip.DATE, RoutineSchedule.skipReason(r, wed))
    assertEquals(RoutineSchedule.Skip.OFF, RoutineSchedule.skipReason(r.copy(enabled = false), MON))
  }

  @Test fun dueAtStart_notBefore_notAfterEnd_notTwice() {
    val d = doc(morning(), bedtime())
    assertNull(RoutineSchedule.dueToStart(d, emptyMap(), at(MON, 7, 14, 59)))
    assertEquals("r1", RoutineSchedule.dueToStart(d, emptyMap(), at(MON, 7, 15))?.id)
    assertEquals("r1", RoutineSchedule.dueToStart(d, emptyMap(), at(MON, 7, 54))?.id) // late boot still starts
    assertNull(RoutineSchedule.dueToStart(d, emptyMap(), at(MON, 7, 55)))
    val run = RoutineSchedule.startRun(morning(), at(MON, 7, 15), manual = false)
    assertNull(RoutineSchedule.dueToStart(d, mapOf("r1" to run), at(MON, 7, 20)))
    assertNull(RoutineSchedule.dueToStart(d, emptyMap(), at(MON + 5, 7, 20))) // Saturday
    assertNull(RoutineSchedule.dueToStart(doc(morning().copy(skips = listOf(wed))), emptyMap(), at(wed, 7, 20)))
  }

  @Test fun startRunDeadlines() {
    val scheduled = RoutineSchedule.startRun(morning(), at(MON, 7, 15), manual = false)
    assertEquals(at(MON, 7, 55), scheduled.deadlineMs)
    assertEquals(MON, scheduled.day)
    val manual = RoutineSchedule.startRun(morning(), at(MON, 18, 0), manual = true)
    assertEquals(at(MON, 18, 40), manual.deadlineMs) // a full routine length from now
  }

  @Test fun nextWake_isNextStartOrGraceEnd() {
    val d = doc(morning(), bedtime())
    assertEquals(at(MON, 7, 15), RoutineSchedule.nextWake(d, emptyMap(), at(MON, 7, 0)))
    val run = RoutineSchedule.startRun(morning(), at(MON, 7, 15), manual = false)
    assertEquals(at(MON, 8, 25), RoutineSchedule.nextWake(d, mapOf("r1" to run), at(MON, 7, 16)))
    val done = RoutineRunLogic.close(run, "done", at(MON, 7, 41))
    assertEquals(at(MON, 19, 30), RoutineSchedule.nextWake(d, mapOf("r1" to done), at(MON, 7, 42)))
    assertEquals(at(MON + 1, 7, 15), RoutineSchedule.nextWake(d, mapOf("r1" to done), at(MON, 20, 0)))
    assertNull(RoutineSchedule.nextWake(doc(), emptyMap(), at(MON, 7, 0)))
  }

  @Test fun expiredRunsCloseThirtyMinutesAfterReadyBy_orWhenRemoved() {
    val d = doc(morning())
    val run = RoutineSchedule.startRun(morning(), at(MON, 7, 15), manual = false)
    assertTrue(RoutineSchedule.expired(d, mapOf("r1" to run), at(MON, 8, 24)).isEmpty())
    assertEquals("auto", RoutineSchedule.expired(d, mapOf("r1" to run), at(MON, 8, 25)).single().second)
    assertEquals("removed", RoutineSchedule.expired(doc(), mapOf("r1" to run), at(MON, 7, 20)).single().second)
  }

  @Test fun aPageIsOverWithItsDayOrItsRun() {
    val late = bedtime().copy(start = 23 * 60, end = 23 * 60 + 40)
    val run = RoutineSchedule.startRun(late, at(MON, 23, 0), manual = false)
    val saved = mapOf("r2" to run)
    assertFalse(RoutineSchedule.pageIsOver(run, saved, at(MON, 23, 59, 59)))
    assertTrue(RoutineSchedule.pageIsOver(run, emptyMap(), at(MON + 1, 0, 0)))
    assertTrue("the clock was set back a day", RoutineSchedule.pageIsOver(run, emptyMap(), at(MON - 1, 23, 10)))
    assertFalse("not saved, storage was full", RoutineSchedule.pageIsOver(run, emptyMap(), at(MON, 23, 10)))
    val closed = RoutineRunLogic.close(run, "phone", at(MON, 23, 20))
    assertTrue(RoutineSchedule.pageIsOver(run, mapOf("r2" to closed), at(MON, 23, 21)))
    val again = RoutineSchedule.startRun(late, at(MON, 23, 30), manual = true)
    assertFalse("started again, and that couldn't be saved", RoutineSchedule.pageIsOver(again, mapOf("r2" to closed), at(MON, 23, 31)))
  }

  @Test fun aRoutineAtMidnightIsDueWhenThePageBeforeItIsOver() {
    val early = morning().copy(days = List(7) { true }, start = 0, end = 30)
    val run = RoutineSchedule.startRun(early, at(MON, 23, 45), manual = true)
    assertTrue(RoutineSchedule.pageIsOver(run, emptyMap(), at(MON + 1, 0, 0)))
    assertEquals("r1", RoutineSchedule.dueToStart(doc(early), emptyMap(), at(MON + 1, 0, 0))?.id)
    val next = RoutineSchedule.startRun(early, at(MON + 1, 0, 0), manual = false)
    assertFalse(RoutineSchedule.pageIsOver(next, mapOf("r1" to next), at(MON + 1, 0, 0)))
  }

  @Test fun widgetAndSheetStatusCopy() {
    val r = morning()
    assertEquals("Today, 7:15 AM", RoutineSchedule.widgetStatus(r, emptyMap(), at(MON, 7, 0), false).text)
    assertEquals("Tomorrow, 7:15 AM", RoutineSchedule.widgetStatus(r, emptyMap(), at(MON, 9, 0), false).text)
    assertEquals("Monday, 7:15 AM", RoutineSchedule.widgetStatus(r, emptyMap(), at(MON + 4, 9, 0), false).text)
    val run = RoutineSchedule.startRun(r, at(MON, 7, 15), manual = false)
    assertEquals(RoutineSchedule.Tone.LIVE, RoutineSchedule.widgetStatus(r, mapOf("r1" to run), at(MON, 7, 20), false).tone)
    assertEquals("On now", RoutineSchedule.widgetStatus(r, mapOf("r1" to run), at(MON, 7, 20), false).text)
    val done = RoutineRunLogic.close(run, "done", at(MON, 7, 41))
    assertEquals("Done at 7:41 AM", RoutineSchedule.widgetStatus(r, mapOf("r1" to done), at(MON, 7, 50), false).text)
    val closed = RoutineRunLogic.close(run, "auto", at(MON, 8, 25))
    assertEquals("Closed at 8:25 AM", RoutineSchedule.widgetStatus(r, mapOf("r1" to closed), at(MON, 8, 30), false).text)
    assertEquals("Skipped today", RoutineSchedule.widgetStatus(r.copy(skips = listOf(wed)), emptyMap(), at(wed, 7, 0), false).text)
    assertEquals("Off", RoutineSchedule.widgetStatus(r.copy(enabled = false), emptyMap(), at(MON, 7, 0), false).text)
    assertEquals("Next: Today, 7:15 AM", RoutineSchedule.statusLine(r, emptyMap(), at(MON, 7, 0), false))
    assertEquals("Done today at 7:41 AM", RoutineSchedule.statusLine(r, mapOf("r1" to done), at(MON, 8, 0), false))
    assertEquals("Switched off in Portal Toolkit", RoutineSchedule.statusLine(r.copy(enabled = false), emptyMap(), at(MON, 8, 0), false))
    assertEquals("Monday to Friday", RoutineSchedule.daysText(r.days))
    assertEquals("Every day", RoutineSchedule.daysText(bedtime().days))
  }

  @Test fun statusCopyFollowsTheHouseholdsClock() {
    val r = bedtime()
    val before = at(MON, 19, 0)
    assertEquals("Today, 7:30 PM", RoutineSchedule.widgetStatus(r, emptyMap(), before, false).text)
    assertEquals("Today, 19:30", RoutineSchedule.widgetStatus(r, emptyMap(), before, true).text)
    assertEquals("Next: Today, 7:30 PM", RoutineSchedule.statusLine(r, emptyMap(), before, false))
    assertEquals("Next: Today, 19:30", RoutineSchedule.statusLine(r, emptyMap(), before, true))
    val run = RoutineSchedule.startRun(r, at(MON, 19, 30), manual = false)
    val done = mapOf("r2" to RoutineRunLogic.close(run, "done", at(MON, 19, 41)))
    val closed = mapOf("r2" to RoutineRunLogic.close(run, "auto", at(MON, 20, 30)))
    val after = at(MON, 21, 0)
    assertEquals("Done at 7:41 PM", RoutineSchedule.widgetStatus(r, done, after, false).text)
    assertEquals("Done at 19:41", RoutineSchedule.widgetStatus(r, done, after, true).text)
    assertEquals("Closed at 20:30", RoutineSchedule.widgetStatus(r, closed, after, true).text)
    assertEquals("Done today at 19:41", RoutineSchedule.statusLine(r, done, after, true))
    assertEquals("Closed today at 8:30 PM", RoutineSchedule.statusLine(r, closed, after, false))
    assertEquals("Closed today at 20:30", RoutineSchedule.statusLine(r, closed, after, true))
  }

  @Test fun noonAndMidnightAreNotMixedUp() {
    val noon = bedtime().copy(start = 720, end = 750)
    assertEquals("Today, 12:00 PM", RoutineSchedule.widgetStatus(noon, emptyMap(), at(MON, 9, 0), false).text)
    assertEquals("Today, 12:00", RoutineSchedule.widgetStatus(noon, emptyMap(), at(MON, 9, 0), true).text)
    val midnight = bedtime().copy(start = 0, end = 30)
    assertEquals("Tomorrow, 12:00 AM", RoutineSchedule.widgetStatus(midnight, emptyMap(), at(MON, 9, 0), false).text)
    assertEquals("Tomorrow, 00:00", RoutineSchedule.widgetStatus(midnight, emptyMap(), at(MON, 9, 0), true).text)
  }
}
