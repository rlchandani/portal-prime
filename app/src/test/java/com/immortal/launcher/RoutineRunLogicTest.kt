/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoutineFixtures.MON
import com.immortal.launcher.RoutineFixtures.at
import com.immortal.launcher.RoutineFixtures.morning
import org.junit.Assert.*
import org.junit.Test

class RoutineRunLogicTest {
  private val r = morning()
  private val run = RoutineSchedule.startRun(r, at(MON, 7, 15), manual = false)
  private val now = at(MON, 7, 30)

  @Test fun tickThenUntick() {
    val ticked = RoutineRunLogic.toggle(r, run, "c0", "all", now)
    assertEquals(RoutineRunLogic.TickEvent.TICKED, ticked.event)
    assertEquals(listOf("c0"), ticked.run.ticks["all"])
    assertTrue(run.ticks.isEmpty()) // immutable: the original run is untouched
    val unticked = RoutineRunLogic.toggle(r, ticked.run, "c0", "all", now)
    assertEquals(RoutineRunLogic.TickEvent.UNTICKED, unticked.event)
    assertEquals(0, RoutineRunLogic.doneCount(r, unticked.run, "all"))
  }

  @Test fun lastTickFinishesTheRun() {
    var cur = run
    var last = RoutineRunLogic.TickEvent.IGNORED
    r.cards.forEach { c -> RoutineRunLogic.toggle(r, cur, c.id, "all", now).also { cur = it.run; last = it.event } }
    assertEquals(RoutineRunLogic.TickEvent.ALL_DONE, last)
    assertEquals(RunStatus.DONE, cur.status)
    assertEquals(now, cur.endedAtMs)
    assertEquals("done", cur.endedBy)
    assertEquals(RoutineRunLogic.TickEvent.IGNORED, RoutineRunLogic.toggle(r, cur, "c0", "all", now).event)
  }

  @Test fun unknownCardOrKidIsIgnored() {
    assertEquals(RoutineRunLogic.TickEvent.IGNORED, RoutineRunLogic.toggle(r, run, "zz", "all", now).event)
    assertEquals(RoutineRunLogic.TickEvent.IGNORED, RoutineRunLogic.toggle(r, run, "c0", "maya", now).event)
  }

  @Test fun twoKidsTickSeparately_andKidDoneMovesToTheNext() {
    val two = r.copy(kids = listOf("maya", "leo"))
    assertEquals(listOf("maya", "leo"), RoutineRunLogic.kidKeys(two))
    assertEquals(listOf("all"), RoutineRunLogic.kidKeys(r.copy(kids = listOf("maya"))))
    var cur = RoutineSchedule.startRun(two, at(MON, 7, 15), manual = false)
    var res: RoutineRunLogic.TickResult? = null
    two.cards.forEach { c -> res = RoutineRunLogic.toggle(two, cur, c.id, "maya", now); cur = res!!.run }
    assertEquals(RoutineRunLogic.TickEvent.KID_DONE, res!!.event)
    assertEquals("leo", RoutineRunLogic.nextKid(two, cur, "maya"))
    assertEquals(RunStatus.RUNNING, cur.status)
    assertEquals(5 to 10, RoutineRunLogic.totals(two, cur))
    two.cards.forEach { c -> res = RoutineRunLogic.toggle(two, cur, c.id, "leo", now); cur = res!!.run }
    assertEquals(RoutineRunLogic.TickEvent.ALL_DONE, res!!.event)
  }

  @Test fun closeAndUndo() {
    val closed = RoutineRunLogic.close(run, "parent", now)
    assertEquals(RunStatus.CLOSED, closed.status)
    val back = RoutineRunLogic.undoClose(closed)!!
    assertEquals(RunStatus.RUNNING, back.status)
    assertNull(back.endedAtMs)
    assertNull(RoutineRunLogic.undoClose(RoutineRunLogic.close(run, "done", now)))
  }

  @Test fun graceEndIsThirtyMinutesPastReadyBy_cappedAtMidnight() {
    assertEquals(at(MON, 8, 25), RoutineRunLogic.graceEndMs(run))
    val late = RoutineSchedule.startRun(morning().copy(start = 1400, end = 1430), at(MON, 23, 20), manual = false)
    assertEquals(at(MON + 1, 0, 0), RoutineRunLogic.graceEndMs(late))
  }

  @Test fun timeBarCopy() {
    assertEquals("25 min left", RoutineRunLogic.timeLine(run, at(MON, 7, 30), false).main)
    assertEquals("Ready by 7:55 AM", RoutineRunLogic.timeLine(run, at(MON, 7, 30), false).sub)
    assertEquals("Almost time", RoutineRunLogic.timeLine(run, at(MON, 7, 54, 30), false).main)
    val late = RoutineRunLogic.timeLine(run, at(MON, 7, 58), false)
    assertTrue(late.late)
    assertEquals("Time to go", late.main)
    assertEquals("3 min past 7:55 AM", late.goal)
    assertEquals(0f, late.fraction)
    assertEquals(0.625f, RoutineRunLogic.timeLine(run, at(MON, 7, 30), false).fraction, 0.001f)
  }

  private fun steps(run: RoutineRun, from: Long, until: Long): List<Long> =
      generateSequence(from) { it + RoutineRunLogic.untilNextStepMs(run, it) }.takeWhile { it <= until }.toList()

  @Test fun thePageShowsEveryNewMinuteAndNewWordOnTime() {
    // By the clock, and "Start now" at an odd moment: its minutes don't end with the clock's.
    val odd = RoutineRun("r1", MON, at(MON, 7, 15, 12) + 345, at(MON, 7, 55, 12) + 345)
    for (each in listOf(run, odd)) {
      val from = each.startMs + 789
      val until = each.deadlineMs + 5 * RoutineDates.MINUTE_MS
      val shown = steps(each, from, until)
      fun words(ms: Long) = RoutineRunLogic.timeLine(each, ms, false).let { listOf(it.main, it.sub, it.goal, it.late) } +
          RoutineDates.minuteOfDay(ms)
      // Between two steps nothing that is written may change.
      shown.zipWithNext { a, b -> assertEquals("$a to $b", words(a), words(b - 1)) }
      assertTrue("Time to go comes at once", each.deadlineMs in shown)
    }
  }

  private fun length(minutes: Int) = run.copy(deadlineMs = run.startMs + minutes * RoutineDates.MINUTE_MS)

  @Test fun theBarStepsOftenerWhenTheRoutineIsShort() {
    val steps = mapOf(5 to 250L, 8 to 250L, 9 to 500L, 17 to 1_000L, 30 to 1_000L, 34 to 2_000L, 40 to 2_000L, 50 to 3_000L,
        60 to 3_000L, 84 to 5_000L, 240 to 5_000L)
    for ((minutes, step) in steps) assertEquals("$minutes min", step, RoutineRunLogic.untilNextStepMs(length(minutes), run.startMs))
    assertEquals("back on the step after a late one", 1_800L, RoutineRunLogic.untilNextStepMs(length(60), run.startMs + 1_200))
    assertEquals(5_000L, RoutineRunLogic.untilNextStepMs(null, at(MON, 7, 0)))
  }

  @Test fun noStepOfTheBarIsWiderThanTwoDotsOnTheWidestPortal() {
    for (minutes in listOf(5, 8, 9, 16, 17, 33, 34, 49, 50, 83, 84, 180)) {
      val each = length(minutes)
      fun bar(ms: Long) = RoutineRunLogic.timeLine(each, ms, false).fraction * 1_920
      steps(each, each.startMs, each.deadlineMs).zipWithNext { a, b ->
        assertTrue("$minutes min: ${bar(a) - bar(b)}", bar(a) - bar(b) <= 2f)
      }
    }
  }

  @Test fun cheerCopy() {
    assertEquals("Ready at 7:41 AM, 14 min early", RoutineRunLogic.cheerLine(run, at(MON, 7, 41), false))
    assertEquals("Ready at 7:58 AM", RoutineRunLogic.cheerLine(run, at(MON, 7, 58), false))
  }

  @Test fun runJsonRoundTrips_andRejectsGarbage() {
    val t = RoutineRunLogic.toggle(r, run, "c1", "all", now).run
    assertEquals(t, RoutineRunLogic.parseRun(RoutineRunLogic.runJson(t)))
    assertNull(RoutineRunLogic.parseRun(org.json.JSONObject().put("rid", "r1")))
  }

  @Test fun timeBarAndCheerFollowTheHouseholdsClock() {
    val evening = RoutineSchedule.startRun(RoutineFixtures.bedtime(), at(MON, 19, 30), manual = false)
    val before = at(MON, 19, 40)
    val after = at(MON, 20, 3)
    val early = RoutineRunLogic.timeLine(evening, before, true)
    assertEquals("Ready by 20:00", early.sub)
    assertEquals("20:00", early.goal)
    assertEquals("Ready by 8:00 PM", RoutineRunLogic.timeLine(evening, before, false).sub)
    assertEquals("3 min past 20:00", RoutineRunLogic.timeLine(evening, after, true).goal)
    assertEquals("3 min past 8:00 PM", RoutineRunLogic.timeLine(evening, after, false).goal)
    assertEquals("Ready at 19:40, 20 min early", RoutineRunLogic.cheerLine(evening, before, true))
    assertEquals("Ready at 7:40 PM, 20 min early", RoutineRunLogic.cheerLine(evening, before, false))
    assertEquals("Ready at 20:03", RoutineRunLogic.cheerLine(evening, after, true))
  }
}
