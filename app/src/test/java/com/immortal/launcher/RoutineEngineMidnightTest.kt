/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.MutableState
import com.immortal.launcher.RoutineFixtures.MON
import com.immortal.launcher.RoutineFixtures.at
import com.immortal.launcher.RoutineFixtures.bedtime
import com.immortal.launcher.RoutineFixtures.doc
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito

/** The real [RoutineEngine.step] around midnight, with a clock and storage of its own. */
class RoutineEngineMidnightTest {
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
  private val run = RoutineSchedule.startRun(late, at(MON, 23, 0), manual = false)
  private val clock = Clock(at(MON, 23, 40))

  private fun field(name: String) = RoutineEngine::class.java.getDeclaredField(name).apply { isAccessible = true }

  @Suppress("UNCHECKED_CAST")
  private fun page(shown: RoutineScreen?) {
    (field("screenState\$delegate").get(null) as MutableState<RoutineScreen?>).value = shown
  }

  private fun portal(runs: List<RoutineRun>, shown: RoutineScreen?) {
    field("app").set(null, Mockito.mock(Context::class.java))
    field("repo").set(null, RoutineRepository(Storage(doc(late), runs), clock))
    page(shown)
  }

  @Before fun engine() {
    // The engine makes its Handler when it is first used.
    Mockito.mockStatic(Looper::class.java).use {
      Mockito.mockConstruction(Handler::class.java).use { RoutineEngine.revision }
    }
    RoutineScreenState.visible = true
  }

  @After fun reset() {
    page(null)
    field("app").set(null, null)
    field("repo").set(null, null)
    RoutineScreenState.running = false
    RoutineScreenState.visible = false
  }

  private fun stepAt(ms: Long): RoutineScreen? {
    clock.now = ms
    RoutineEngine.step()
    return RoutineEngine.screen
  }

  @Test fun thePageStaysUntilMidnightAndThenGoesQuietly() {
    portal(listOf(run), RoutineScreen(late, run, preview = false, kidTab = RoutineRunLogic.ALL))
    assertNotNull(stepAt(at(MON, 23, 40)))
    assertNotNull(stepAt(at(MON, 23, 59, 59)))
    assertNull(stepAt(at(MON + 1, 0, 0)))
    assertNull("no stars", RoutineEngine.cheer)
    assertNull(stepAt(at(MON + 1, 0, 1)))
  }

  @Test fun theAlarmAtMidnightIsMissedAndTheNextStepStillClosesIt() {
    portal(listOf(run), RoutineScreen(late, run, preview = false, kidTab = RoutineRunLogic.ALL))
    assertNull(stepAt(at(MON + 1, 0, 5)))
  }

  @Test fun aRestartAfterMidnightOpensNothing() {
    portal(listOf(run), shown = null)
    assertNull(stepAt(at(MON + 1, 0, 5)))
  }

  @Test fun aPreviewKeepsItsOwnEnd() {
    val preview = RoutineScreen(late, run, preview = true, kidTab = RoutineRunLogic.ALL)
    portal(emptyList(), preview)
    assertEquals(preview, stepAt(at(MON + 1, 0, 1)))
  }
}
