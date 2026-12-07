/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** The per-Portal wake engine switch and the wake counts the trial compares. */
class WakeEngineTrialTest {
  private val pacific = TimeZone.getTimeZone("America/Los_Angeles")
  /** 2026-12-05 10:00 Pacific. */
  private val tenAm = 1796493600000L
  private val hour = 3_600_000L

  @Test fun anExplicitChoiceWinsOverTheBuildFlag() {
    assertTrue(WakeEngineChoice.owwOn(buildFlag = false, choice = "oww"))
    assertFalse(WakeEngineChoice.owwOn(buildFlag = true, choice = "micro"))
    assertFalse(WakeEngineChoice.owwOn(buildFlag = false, choice = null))
    assertTrue(WakeEngineChoice.owwOn(buildFlag = true, choice = null))
  }

  @Test fun offRunsNeitherEngine() {
    assertFalse(WakeEngineChoice.owwOn(buildFlag = true, choice = "off"))
  }

  @Test fun eventsRoundTripAndJunkIsDropped() {
    val events = listOf(WakeLog.Event(tenAm, "oww", 0.91f), WakeLog.Event(tenAm + hour, "micro", 0.55f))
    assertEquals(events, WakeLog.decode(WakeLog.encode(events)))
    assertEquals(emptyList<WakeLog.Event>(), WakeLog.decode("not json"))
    assertEquals(1, WakeLog.decode("[[0,\"oww\",0.9],[$tenAm,\"oww\",0.9],[$tenAm,\"\",0.5]]").size)
  }

  @Test fun theLogKeepsOnlyTheNewestEvents() {
    var events = emptyList<WakeLog.Event>()
    repeat(WakeLog.MAX_EVENTS + 5) { events = WakeLog.append(events, WakeLog.Event(tenAm + it, "oww", 0.9f)) }
    assertEquals(WakeLog.MAX_EVENTS, events.size)
    assertEquals(tenAm + 5, events.first().atMs)
  }

  @Test fun theSummaryCountsPerDayHourAndWakingHour() {
    val events = listOf(WakeLog.Event(tenAm, "oww", 0.9f), WakeLog.Event(tenAm + hour, "oww", 0.8f),
        WakeLog.Event(tenAm + 15 * hour, "oww", 0.7f)) // 01:00 next day: not a waking hour
    val s = WakeLog.summarize(events, nowMs = tenAm + 16 * hour, zone = pacific)
    assertEquals(3, s.total)
    assertEquals(mapOf("oww" to 3), s.byEngine)
    assertEquals(mapOf("2026-12-05" to 2, "2026-12-06" to 1), s.byDay)
    assertEquals(1, s.byHour[10]); assertEquals(1, s.byHour[11]); assertEquals(1, s.byHour[1])
    // 10:00 → 02:00 next day covers 12 waking hours (10–21 h); 2 waking wakes / 12 h.
    assertEquals(0.17, s.perWakingHour, 0.001)
  }
}
