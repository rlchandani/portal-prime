/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** A lost signal or a failed exchange is made up for within 17 minutes, and Portals that agree stay silent. */
class HouseholdBeatTest {
  private val minute = 60_000L
  private var nowMs = 0L
  private val due = mutableListOf<Pair<Long, () -> Unit>>()
  private val later: (Long, () -> Unit) -> Unit = { delayMs, block -> due += nowMs + delayMs to block }

  private fun advance(ms: Long) {
    val end = nowMs + ms
    while (true) {
      val next = due.filter { it.first <= end }.minByOrNull { it.first } ?: break
      due.remove(next)
      nowMs = maxOf(nowMs, next.first)
      next.second()
    }
    nowMs = end
  }

  private fun beat(vararg parts: () -> Unit, ready: () -> Boolean = { true }, shift: () -> Long = { 0L }): HouseholdBeat =
      HouseholdBeat(ready, parts.toList(), later, { nowMs }, shift)

  // ----- the beat

  @Test fun everythingSharedIsSaidEveryQuarterOfAnHour() {
    val said = mutableListOf<String>()
    beat({ said += "list" }, { said += "reminders" }, { said += "chores" }).start()
    advance(15 * minute - 1)
    assertEquals(emptyList<String>(), said)
    advance(1)
    assertEquals(listOf("list", "reminders", "chores"), said)
    advance(45 * minute)
    assertEquals(4 * 3, said.size)
  }

  @Test fun theShiftStaysInsideItsBounds() {
    for (shift in listOf(-1L, 0L, 1L, 2 * minute, 60 * minute)) {
      due.clear(); nowMs = 0L
      val at = mutableListOf<Long>()
      beat({ at += nowMs }, shift = { shift }).start()
      advance(17 * minute)
      assertTrue("shift $shift: $at", at.single() in 15 * minute..17 * minute)
    }
    due.clear(); nowMs = 0L
    val at = mutableListOf<Long>()
    repeat(50) { HouseholdBeat({ true }, listOf({ at += nowMs }), later, { nowMs }).start() }
    advance(17 * minute)
    assertEquals(50, at.size)
    assertTrue("not all at once", at.distinct().size > 1)
  }

  @Test fun withoutAHouseholdKeyNothingIsSaidUntilThereIsOne() {
    var said = 0
    var key = false
    beat({ said++ }, ready = { key }).start()
    advance(60 * minute)
    assertEquals(0, said)
    key = true
    advance(15 * minute)
    assertEquals(1, said)
  }

  @Test fun oneThatFailsHoldsUpNeitherTheOthersNorTheNextBeat() {
    Mockito.mockStatic(Log::class.java).use {
      var said = 0
      beat({ throw IllegalStateException("broken") }, { said++ }).start()
      advance(30 * minute)
      assertEquals(2, said)
    }
  }

  @Test fun aBeatMissedAsleepComesOnceWithTheScreen() {
    var said = 0
    val beat = beat({ said++ })
    beat.start()
    advance(0)
    beat.screenOn()
    advance(0)
    assertEquals("not due yet", 0, said)
    nowMs += 8 * 60 * minute // asleep: the clock went on, the timer didn't
    beat.screenOn(); beat.screenOn()
    val waiting = due.toList()
    due.clear()
    waiting.filter { it.second !== waiting.first().second }.forEach { it.second() }
    assertEquals(1, said)
    waiting.first().second() // the old timer, at last
    assertEquals(1, said)
    advance(15 * minute)
    assertEquals(2, said)
  }

  // ----- two and three Portals

  /** Portals with real chores, digests and merges; [lost] swallows the signals. */
  private inner class Home(vararg states: ChoreState) {
    val chores = states.toMutableList()
    var requests = 0
    var lost = false

    fun say(from: Int) {
      if (lost) return
      val digest = ChoreCodec.digest(chores[from])
      chores.indices.filter { it != from && ChoreCodec.digest(chores[it]) != digest }.forEach { to ->
        requests++
        val merged = ChoreMerge.merge(chores[from], chores[to])
        val changed = chores[from] != merged
        chores[from] = merged; chores[to] = merged
        if (changed) say(from)
      }
    }

    fun start() = chores.indices.forEach { i -> beat({ say(i) }, shift = { i * minute }).start() }
    val same: Boolean get() = chores.map(ChoreCodec::digest).distinct().size == 1
  }

  private val ticked = ChoreFixtures.tick(ChoreFixtures.state, "chbath", "kidleo", ChoreFixtures.MONDAY + 1, "tick01")

  @Test fun aLostSignalIsMadeUpForAtTheNextBeat() {
    val home = Home(ChoreFixtures.state, ChoreFixtures.state)
    home.start()
    home.lost = true
    home.chores[0] = ticked
    home.say(0)
    advance(5 * minute)
    home.lost = false
    assertEquals(false, home.same)
    advance(12 * minute)
    assertTrue(home.same)
    assertEquals(setOf("tick01"), home.chores[1].ticks.keys)
  }

  @Test fun portalsThatAgreeAskNothing() {
    val home = Home(ticked, ticked, ticked)
    home.start()
    advance(24 * 60 * minute)
    assertEquals(0, home.requests)
  }

  @Test fun oneDifferenceAmongThreeIsNoStorm() {
    val home = Home(ticked, ChoreFixtures.state, ChoreFixtures.state)
    home.start()
    advance(24 * 60 * minute)
    assertTrue(home.same)
    assertEquals(2, home.requests)
  }

  @Test fun anOlderCopyBringsNothingDeletedBackAndUndoesNoTick() {
    val approved = ChoreFixtures.ok(ChoreOps.approve(ticked, "tick01", ChoreFixtures.KITCHEN))
    val newer = ChoreFixtures.ok(ChoreOps.deleteChore(approved, "chbed", ChoreFixtures.KITCHEN))
    for (states in listOf(listOf(newer, ticked), listOf(ticked, newer))) {
      due.clear(); nowMs = 0L
      val home = Home(*states.toTypedArray())
      home.start()
      advance(17 * minute)
      home.chores.forEach { s ->
        assertEquals(TickStatus.APPROVED, s.ticks.getValue("tick01").status)
        assertTrue(s.chores.getValue("chbed").deleted)
      }
    }
  }

  // ----- failed exchanges

  private val kitchen = HouseholdListPeerAuth.Signal("aaaaaaaaaaaa", "192.168.0.10", 8080)
  private val bedroom = HouseholdListPeerAuth.Signal("bbbbbbbbbbbb", "192.168.0.11", 8080)
  private val tried = mutableListOf<HouseholdListPeerAuth.Signal>()
  private var works = false
  private val cancelled = mutableSetOf<Runnable>()
  private val retries: PeerRetries = PeerRetries(later = { delayMs, r -> later(delayMs) { if (r !in cancelled) r.run() } },
      cancel = { cancelled += it }, attempt = { exchange(it) })

  private fun exchange(signal: HouseholdListPeerAuth.Signal) {
    tried += signal
    if (works) retries.clear(signal) else retries.failed(signal)
  }

  @Test fun afterThreeQuickTriesItGoesOnWithEachBeatUntilItWorks() {
    exchange(kitchen)
    retries.beat()
    assertEquals("a quick try is still to come", 1, tried.size)
    advance(10 * minute)
    assertEquals(4, tried.size)
    retries.beat()
    assertEquals(5, tried.size)
    works = true
    retries.beat()
    assertEquals(6, tried.size)
    retries.beat()
    assertEquals("done", 6, tried.size)
  }

  @Test fun aPortalThatStaysOffIsLeftAloneAfterADay() {
    exchange(kitchen)
    advance(10 * minute)
    repeat(200) { retries.beat() }
    assertEquals(4 + PeerRetries.MAX_BEATS, tried.size)
  }

  @Test fun anotherPortalThatWorksDoesNotEndTheTriesOfTheFirst() {
    exchange(kitchen)
    works = true
    exchange(bedroom)
    advance(5_000L)
    assertEquals(listOf(kitchen, bedroom, kitchen), tried)
  }

  @Test fun newsFromAPortalBeginsItsTriesAgain() {
    exchange(kitchen)
    advance(10 * minute)
    retries.clear(kitchen)
    val fresh = kitchen.copy(digest = "cccccccccccc")
    exchange(fresh)
    advance(10 * minute)
    assertEquals(List(4) { kitchen } + List(4) { fresh }, tried)
  }
}
