/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class CriticalPingTest {
  private var timeMs = 0L
  private val ping = CriticalPing { timeMs }
  private val timers = mutableListOf<Pair<Long, () -> Unit>>()
  private fun later(ms: Long, block: () -> Unit) { timers += timeMs + ms to block }
  private fun advanceTo(ms: Long) {
    timeMs = ms
    timers.filter { it.first <= ms }.forEach { timers.remove(it); it.second() }
  }

  @Test fun aSoundWaitsForThePingAndNoLonger() {
    val played = mutableListOf<Long>()
    ping.after(::later) { played += timeMs }
    ping.sounding(5_800)
    advanceTo(1_000); ping.after(::later) { played += timeMs }
    advanceTo(5_799)
    assertEquals(listOf(0L), played)
    advanceTo(5_800); ping.after(::later) { played += timeMs }
    assertEquals(listOf(0L, 5_800L, 5_800L), played)
  }

  @Test fun aSecondAlertsPingIsWaitedForToo() {
    var played = false
    ping.sounding(5_800); ping.after(::later) { played = true }
    advanceTo(5_000); ping.sounding(5_800)
    advanceTo(5_800)
    assertTrue(!played)
    advanceTo(10_800)
    assertTrue(played)
  }

  @Test fun aMessageAlreadyPlayingStopsWhenThePingStarts() {
    val before = CriticalAnswers.silenceMessages
    var silenced = 0
    CriticalAnswers.silenceMessages = { silenced++ }
    try {
      CriticalPing.household.sounding(0L)
      assertEquals(1, silenced)
    } finally { CriticalAnswers.silenceMessages = before }
  }

  @Test fun answeringTheAlertSilencesMessages() {
    val before = CriticalAnswers.silenceMessages
    var silenced = 0
    CriticalAnswers.silenceMessages = { silenced++ }
    try {
      val alert = CcAlert("test:ping", CcSeverity.CRITICAL, CcKind.entries.first(), "binary_sensor.smoke", "Smoke", "", 1L, CcAlertAction.entries.first())
      CriticalAnswers.answer(Mockito.mock(android.content.Context::class.java), alert)
      assertEquals(1, silenced)
      CriticalAnswers.note("answered:elsewhere")
      assertEquals("an answer on another Portal leaves this one alone", 1, silenced)
    } finally { CriticalAnswers.silenceMessages = before }
  }
}
