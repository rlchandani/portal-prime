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
import java.io.File
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The routine page around midnight, when the real [RoutineRepository] forgets yesterday's runs. [RoutineEngine] holds a
 * Handler and can't be loaded here, so its decisions are made in [RoutineSchedule] and tested there.
 */
class RoutineMidnightTest {
  private class Clock(var now: Long) : RoutineClock {
    override fun nowLocalMs(): Long = now
    override fun toUtcMs(localMs: Long): Long = localMs
  }

  private class Storage(private val doc: RoutineDoc, private val runs: List<RoutineRun>) : RoutineStorage {
    override fun readDoc(): String = RoutineCodec.docJson(doc).toString()
    override fun readRuns(): String = JSONArray().apply { runs.forEach { put(RoutineRunLogic.runJson(it)) } }.toString()
    override fun writeDoc(json: String): Boolean = error("nothing changes the routines")
    override fun writeRuns(json: String): Boolean = error("nothing changes the runs")
  }

  private val late = bedtime().copy(start = 23 * 60, end = 23 * 60 + 40)
  private val early = bedtime().copy(id = "r3", name = "Night", start = 0, end = 30)
  private val run = RoutineSchedule.startRun(late, at(MON, 23, 0), manual = false)
  private val page = RoutineScreen(late, run, preview = false, kidTab = RoutineRunLogic.ALL)
  private val clock = Clock(at(MON, 23, 40))
  private val repo = RoutineRepository(Storage(doc(late, early), listOf(run)), clock)

  private fun pageAt(ms: Long, shown: RoutineScreen? = page): RoutineScreen? {
    clock.now = ms
    return RoutineSchedule.pageAfter(shown, repo.runs(), ms)
  }

  @Test fun thePageStaysUntilMidnightAndThenGoes() {
    assertEquals(page, pageAt(at(MON, 23, 40)))
    assertEquals(page, pageAt(at(MON, 23, 59, 59)))
    assertNull(pageAt(at(MON + 1, 0, 0)))
    assertNull(pageAt(at(MON + 1, 0, 1)))
  }

  @Test fun aMissedAlarmAtMidnightClosesItAtTheNextStep() = assertNull(pageAt(at(MON + 1, 0, 5)))

  @Test fun yesterdaysRunIsNotClosedWithAToastAfterMidnight() {
    clock.now = at(MON + 1, 0, 0)
    assertTrue(RoutineSchedule.expired(repo.doc(), repo.runs(), clock.now).isEmpty())
  }

  @Test fun aRestartAfterMidnightOpensNothing() {
    clock.now = at(MON + 1, 0, 35)
    assertNull(pageAt(clock.now, shown = null))
    assertNull(RoutineSchedule.active(repo.runs()))
    assertNull(RoutineSchedule.dueToStart(repo.doc(), repo.runs(), clock.now))
  }

  @Test fun theNextRoutineAtMidnightFindsNoPageInItsWay() {
    assertNull(pageAt(at(MON + 1, 0, 0)))
    assertEquals("r3", RoutineSchedule.dueToStart(repo.doc(), repo.runs(), clock.now)?.id)
    val next = RoutineSchedule.startRun(early, clock.now, manual = false)
    val opened = page.copy(routine = early, run = next)
    assertEquals(opened, RoutineSchedule.pageAfter(opened, mapOf("r3" to next), clock.now))
  }

  @Test fun aPreviewKeepsItsOwnEnd() {
    val preview = page.copy(preview = true)
    assertEquals(preview, pageAt(at(MON + 1, 0, 1), preview))
  }

  /** The one thing only the source can tell: the engine asks, and does so before it opens the next routine. */
  @Test fun theEngineAsksBeforeItLooksForTheNextRoutine() {
    val rel = "src/main/java/com/immortal/launcher/RoutineEngine.kt"
    val step = listOf(File(rel), File("app/$rel")).first { it.exists() }.readText()
        .substringAfter("fun step() {").substringBefore("\n  }\n")
    val asks = step.indexOf("screen = RoutineSchedule.pageAfter(screen, runs, now)")
    assertTrue("step doesn't ask", asks >= 0)
    assertTrue("too late: the old page is still in the way", asks < step.indexOf("RoutineSchedule.active(runs)"))
  }
}
