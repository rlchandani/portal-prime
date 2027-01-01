/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.IntercomAskBook.Status
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/**
 * A baby monitor on bad Wi-Fi: the rules of both Portals over one made-up line, second by second, with what the parent
 * hears. The line is down for [gaps] (begin, length); nothing else is made up but the clock.
 */
class IntercomLineTest {
  private class Night(private val gaps: List<Pair<Long, Long>>, private val untilS: Long) {
    var now = 0L
    private val due = mutableListOf<Pair<Long, () -> Unit>>()
    val heard = mutableListOf<Pair<Long, String>>()
    val tries = mutableListOf<Long>()
    var closedAt: Long? = null
    private val room = IntercomWait(asked = true) { now }
    private val asking = MutableStateFlow<Status>(Status.Listening(IntercomAskBook.Peer("den-id", "Den", "host"), "a1b2c3d4e5f60718", 0L))
    private val loss = IntercomLoss({ delayMs, block -> due += (now + delayMs) to block }, { now }) { heard += now / S to "loss" }
    private val ending = IntercomAskEnding(asking, loss) { heard += now / S to "over" }

    private fun up() = gaps.none { (from, long) -> now >= from * S && now < (from + long) * S }
    private fun open() = now < untilS * S

    private fun pass(ms: Long) {
      repeat((ms / STEP).toInt()) {
        now += STEP
        due.filter { it.first <= now }.also { due.removeAll(it) }.forEach { it.second() }
        if (closedAt == null && room.over) closedAt = now / S
      }
    }

    private fun connect(): IntercomWait.Visit? {
      tries += now
      if (!up()) { pass(2_000); return null } // nobody answers
      if (closedAt != null) return null
      return room.joined(PARENT).also { room.sign(PARENT) }
    }

    /** Sound every moment and a sign every 5 s, until nothing has come for [IntercomSockets.SILENT_PEER_MS]. */
    private fun play(visit: IntercomWait.Visit): Boolean {
      var sign = now
      while (open() && up()) {
        pass(STEP)
        if (up() && now - sign >= IntercomSockets.SIGN_MS) { sign = now; room.sign(PARENT) }
      }
      if (open()) pass(IntercomSockets.SILENT_PEER_MS.toLong())
      room.left(visit, goodbye = false)
      return false
    }

    fun run(): LanAudioEnd? = IntercomListening({ open() }, ::connect, ::play, { _, _ -> true }, { }, ::pass, { now }, loss::told,
        roomCloses = { true }).run { }.also { if (it != null) ending.byItself(Mockito.mock(Context::class.java), it.text) }
  }

  @Test fun gapsOfThirtyAndSixtySecondsGoOnWithoutANewAllow() {
    for (gap in listOf(30L, 60L)) {
      val night = Night(listOf(100L to gap), untilS = 400)
      assertNull("$gap s: still listening at the end", night.run())
      assertNull("$gap s: the room never closed", night.closedAt)
      assertEquals("$gap s: one ping, ten seconds after the sound stopped", listOf(110L to "loss"), night.heard)
    }
  }

  @Test fun aGapOfEightySecondsEndsItOnBothSides() {
    val night = Night(listOf(100L to 80L), untilS = 400)
    assertEquals(LanAudioEnd.ROOM_CLOSED, night.run())
    assertTrue("the room closed at ${night.closedAt}", night.closedAt!! in 170L..176L)
    assertEquals(listOf("loss", "over"), night.heard.map { it.second })
    assertEquals(110L, night.heard[0].first)
    assertTrue("the end is heard at ${night.heard[1]}", night.heard[1].first in 176L..184L)
  }

  @Test fun aHiccupIsNotHeard() {
    val night = Night(listOf(100L to 7L), untilS = 200)
    assertNull(night.run())
    assertEquals(emptyList<Any>(), night.heard)
  }

  @Test fun everyLossIsHeardHoweverSoonAfterTheLast() {
    val night = Night(listOf(100L to 30L, 200L to 30L, 300L to 80L), untilS = 600)
    assertEquals(LanAudioEnd.ROOM_CLOSED, night.run())
    assertEquals(listOf("loss", "loss", "loss", "over"), night.heard.map { it.second })
  }

  @Test fun aLossOfTheLastSessionIsNotHeardInTheNext() {
    val due = mutableListOf<() -> Unit>()
    var sounds = 0
    val loss = IntercomLoss({ _, block -> due += block }, { 0L }) { sounds++ }
    loss.told(LanLink.LOST)
    loss.over() // Stop, and Listen again at once
    loss.told(LanLink.LOST)
    due[0]()
    assertEquals(0, sounds)
    due[1]()
    assertEquals(1, sounds)
  }

  @Test fun aLinkThatFlickersIsOneLoss() {
    val night = Night(listOf(100L to 20L, 123L to 20L), untilS = 300)
    assertNull(night.run())
    assertEquals(listOf(110L to "loss"), night.heard)
  }

  @Test fun theRoomIsTriedEveryTwoToThreeSeconds() {
    val night = Night(listOf(100L to 60L), untilS = 200)
    night.run()
    val apart = night.tries.drop(1).zipWithNext { a, b -> b - a }
    assertTrue("$apart", apart.size > 15 && apart.all { it in 2_000L..3_000L })
  }

  private companion object {
    const val S = 1_000L
    const val STEP = 250L
    const val PARENT = "parent-id"
  }
}
