/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Alerts screen lists as resolved, for alerts that came and went while nobody looked, and after a restart. */
class CcEngineAlertHistoryTest {
  private val leak = "binary_sensor.leak"

  /** Connected in the background: no screen is ever opened. */
  private fun background(configure: FakeCcHost.() -> Unit = {}) = CcEngineRig(configure).apply {
    engine.install(); sched.runDue()
    answer("off", CcEngineRig.T0 - 60_000L)
  }

  private fun CcEngineRig.answer(leakState: String, since: Long) {
    handshake()
    reply("subscribe_entities")
    event("subscribe_entities", JSONObject().put("a", JSONObject().put(leak,
        CcEngineRig.state(leakState, "Leak", "moisture").put("lc", since / 1000.0))))
    advance(CcEngine.FLUSH_MS)
  }

  /** The sensor changes now; returns when, as it is read from Home Assistant's seconds. */
  private fun CcEngineRig.leakBecomes(state: String): Long {
    val at = sched.now
    event("subscribe_entities", JSONObject().put("c", JSONObject().put(leak,
        JSONObject().put("+", JSONObject().put("s", state).put("lc", at / 1000.0)))))
    advance(CcEngine.FLUSH_MS)
    return CcEntityParser.secondsMs(at / 1000.0)
  }

  private fun CcEngineRig.rows() = engine.history.resolved.value

  @Test fun whatCameAndWentUnseenIsThereWithItsTime() {
    val r = background()
    r.advance(10_000L - CcEngine.FLUSH_MS)
    val wet = r.leakBecomes("on")
    assertEquals("not while it lasts", emptyList<CcResolvedAlert>(), r.rows())
    r.advance(4_900L)
    val dry = r.leakBecomes("off")
    val row = r.rows().single()
    assertEquals(leak to wet, row.alert.entityId to row.alert.since)
    assertEquals(dry + CcEngine.FLUSH_MS, row.at)
    assertTrue("nobody had a screen open", r.engine.visible == 0)
  }

  @Test fun itIsStillThereAfterARestart() {
    val r = background()
    r.leakBecomes("on"); r.leakBecomes("off")
    r.advance(ALERT_HISTORY_SAVE_MS)
    val again = CcEngineRig { alertHistory = r.host.alertHistory }
    again.engine.install(); again.sched.runDue()
    assertEquals("also before Home Assistant answers", r.rows(), again.rows())
    assertEquals(1, again.rows().size)
    again.advance(ALERT_HISTORY_SAVE_MS)
    assertEquals("nothing new, nothing written", 0, again.host.savedAlertHistory.size)
  }

  @Test fun manyChangesAreOneWrite() {
    val r = background()
    repeat(5) { r.leakBecomes("on"); r.advance(900L); r.leakBecomes("off"); r.advance(900L) }
    assertEquals(5, r.rows().size)
    assertEquals(0, r.host.savedAlertHistory.size)
    r.advance(ALERT_HISTORY_SAVE_MS)
    assertEquals(listOf(5), r.host.savedAlertHistory.map { it.size })
  }

  @Test fun aLostConnectionIsNotTheEnd() {
    val r = background()
    r.leakBecomes("on")
    r.fail()
    assertEquals(emptyList<CcResolvedAlert>(), r.rows())
    r.advance(CcBackoff.FIRST_MS)
    r.answer("unavailable", r.sched.now)
    assertEquals("the sensor says nothing yet", emptyList<CcResolvedAlert>(), r.rows())
    // Home Assistant was restarted: the same water, counted from now on.
    val since = r.leakBecomes("on")
    assertEquals(emptyList<CcResolvedAlert>(), r.rows())
    r.leakBecomes("off")
    assertEquals(listOf(since), r.rows().map { it.alert.since })
  }

  @Test fun itEndedWhileTheConnectionWasLost() {
    val r = background()
    val wet = r.leakBecomes("on")
    r.fail()
    r.advance(CcBackoff.FIRST_MS)
    r.answer("off", r.sched.now)
    assertEquals(listOf(wet), r.rows().map { it.alert.since })
  }

  @Test fun aDismissedAlertIsOneRowAndMovesUpWhenItIsOver() {
    val r = background()
    r.leakBecomes("on")
    val alert = r.state.alerts().single()
    r.engine.dismissAlert(alert, Long.MAX_VALUE); r.sched.runDue()
    val dismissed = r.rows().single()
    assertEquals(alert.id, dismissed.alert.id)
    r.advance(1_000L)
    r.event("subscribe_entities", CcEngineRig.diff(leak, "on")); r.advance(CcEngine.FLUSH_MS)
    assertEquals("still wet", listOf(dismissed), r.rows())
    r.leakBecomes("off")
    assertEquals(alert.id, r.rows().single().alert.id)
    assertTrue(r.rows().single().at > dismissed.at)
  }

  @Test fun aDryRunLeavesNoTrace() {
    val r = background { dry = true }
    r.leakBecomes("on"); r.leakBecomes("off")
    r.advance(ALERT_HISTORY_SAVE_MS)
    assertEquals(emptyList<CcResolvedAlert>(), r.rows())
    assertEquals(0, r.host.savedAlertHistory.size)
  }

  @Test fun theLogTellsNothingAboutIt() {
    val r = background()
    val before = r.log.lines.size
    r.leakBecomes("on"); r.leakBecomes("off")
    r.advance(ALERT_HISTORY_SAVE_MS)
    assertEquals(emptyList<String>(), r.log.lines.drop(before).filter { "leak" in it.lowercase() || "alert" in it.lowercase() })
  }
}
