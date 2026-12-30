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

/** A timer that rings here after all did not end while this Portal was off, though nobody may answer it. */
class EndedTimerRingTest {
  private val minute = 60_000L
  private val portal = TimerPortal(1_804_270_320_000L)

  /** Rings for its ten minutes without an answer. */
  private fun TimerPortal.ringsOut(id: String) {
    assertEquals(SharedTimerState.RINGING, timer(id)?.state)
    assertTrue("while it rings", told().isEmpty())
    nowMs += SharedTimer.RING_TIMEOUT_MS
    SharedTimers.expireRing(context, id)
    assertTrue(timer(id)!!.let { it.state == SharedTimerState.DONE && it.settled })
  }

  private fun TimerPortal.note(vararg due: SharedTimer) = EndedTimers.started(context, due.toList(), TimerPortal.SELF, elapsedMs = 5_000L)

  @Test fun armedRingsAndNobodyAnswers() = portal.use {
    val pasta = running("e0000001", "Pasta", nowMs - 3 * minute)
    note(pasta)
    assertEquals("until it rings", listOf("Pasta"), told())
    assertTrue(SharedTimers.onAlarm(context, pasta.id))
    ringsOut(pasta.id)
    assertTrue(told().isEmpty())
    forget(); note()
    assertTrue("after another start", told().isEmpty())
  }

  @Test fun theNoteArrivesAfterTheRing() = portal.use {
    val pasta = running("e0000002", "Pasta", nowMs - 3 * minute)
    assertTrue(SharedTimers.onAlarm(context, pasta.id))
    note(pasta)
    ringsOut(pasta.id)
    EndedTimers.clockSet(context, listOf(pasta), TimerPortal.SELF, emptySet(), elapsedMs = 6_000L)
    assertTrue(told().isEmpty())
  }

  @Test fun anotherRoomsRingIsHeardHereToo() = portal.use {
    val pasta = running("e0000003", "Pasta", nowMs - 3 * minute)
    note(pasta)
    SharedTimers.commit(context, SharedTimerOps.ring(pasta, nowMs, "den-id")!!, SharedTimerWire.DONE, broadcast = false)
    ringsOut(pasta.id)
    assertTrue(told().isEmpty())
  }

  @Test fun theOthersAndALaterEndOfTheSameTimerAreStillTold() = portal.use {
    val pasta = running("e0000004", "Pasta", nowMs - 3 * minute)
    val tea = running("e0000005", "Tea", nowMs - 5 * minute)
    note(pasta, tea)
    SharedTimers.onAlarm(context, pasta.id)
    assertEquals(listOf("Tea"), told())
    SharedTimers.act(context, SharedTimerAction.ADD, pasta.id)
    val more = timer(pasta.id)!!
    nowMs = more.endAtMs + minute
    note(more)
    assertEquals("one more minute, and then the power went", listOf("Tea", "Pasta"), told())
  }
}
