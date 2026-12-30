/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.ReminderFixtures.NOW
import com.immortal.launcher.ReminderFixtures.reminder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Which due reminder is on the banner: every due moment is announced once, on time, and leaves when it is over. */
class ReminderTurnsTest {
  private val bins = reminder("rbins0001", "Bins out", due = NOW)
  private val milk = reminder("rmilk0001", "Pick up milk", due = NOW)

  /** One Portal: its replica, its clock, and every announcement it made (what the chime follows). */
  private class Room(vararg reminders: Reminder) {
    var state = ReminderState(reminders.associateBy { it.id })
    var turns = ReminderTurns()
    var now = NOW
    val announced = mutableListOf<ReminderMoment>()
    val banner: String? get() = turns.shown?.moment?.id

    fun at(ms: Long) = apply { now = ms; take(turns.check(state, now)) }
    fun put(r: Reminder) = apply { state = ReminderState(state.reminders + (r.id to r)); at(now) }
    fun dismiss() = apply { take(turns.advance(state, now)) }
    /** Only what was announced is saved. */
    fun restart() = apply { turns = ReminderTurns(announced = turns.announced) }

    private fun take(next: ReminderTurns) {
      next.shown?.takeIf { it != turns.shown }?.let { announced += it.moment }
      turns = next
    }
  }

  private fun moment(r: Reminder, due: Long = NOW) = ReminderMoment(r.id, due)

  @Test fun oneMovedWhileItShowsLeavesAndIsAnnouncedAgainAtItsNewTime() {
    for (later in listOf(2 * MINUTE, 10 * MINUTE, 60 * MINUTE)) {
      val room = Room(bins).at(NOW)
      assertEquals(bins.id, room.banner)
      room.put(bins.copy(dueMs = NOW + later))
      assertNull("moved, so it leaves", room.banner)
      room.at(NOW + later - 1)
      assertNull("not early", room.banner)
      room.at(NOW + later).at(NOW + later + 1)
      assertEquals(bins.id, room.banner)
      assertEquals(listOf(moment(bins), moment(bins, NOW + later)), room.announced)
    }
  }

  @Test fun theNextOneTakesTheBannerOfAMovedOne() {
    val room = Room(bins, milk).at(NOW)
    val (first, second) = room.turns.shown!!.moment to room.turns.waiting.single()
    room.put(room.state.reminders.getValue(first.id).copy(dueMs = NOW + 10 * MINUTE))
    assertEquals(second.id, room.banner)
    room.at(NOW + 10 * MINUTE)
    assertEquals("the second one is still up", second.id, room.banner)
    room.dismiss()
    assertEquals(first.id, room.banner)
    assertEquals(listOf(first, second, first.copy(dueMs = NOW + 10 * MINUTE)), room.announced)
  }

  @Test fun oneMovedWhileItWaitsIsNotShownUntilItsNewTime() {
    val room = Room(bins, milk).at(NOW)
    val waiting = room.turns.waiting.single()
    room.put(room.state.reminders.getValue(waiting.id).copy(dueMs = NOW + 10 * MINUTE)).dismiss()
    assertNull(room.banner)
    room.at(NOW + 10 * MINUTE)
    assertEquals(waiting.id, room.banner)
    assertEquals(1, room.announced.count { it.id == waiting.id })
  }

  @Test fun oneMovedWhileItWaitsAndMovedBackIsStillShown() {
    val room = Room(bins, milk).at(NOW)
    val waiting = room.state.reminders.getValue(room.turns.waiting.single().id)
    room.put(waiting.copy(dueMs = NOW + 60 * MINUTE)).at(NOW + MINUTE).put(waiting).dismiss()
    assertEquals(waiting.id, room.banner)
    assertEquals(1, room.announced.count { it.id == waiting.id })
  }

  @Test fun anEmptyReplicaFilledAgainAnnouncesNothingTwice() {
    val room = Room(bins).at(NOW).restart()
    room.state = ReminderState()
    room.at(NOW + MINUTE).put(bins)
    assertNull(room.banner)
    room.state = ReminderState()
    room.at(NOW + ReminderDue.LATE_LIMIT_MS + 1)
    assertEquals("not kept for ever", emptySet<String>(), room.turns.announced)
  }

  @Test fun aRestartKeepsTheWaitingOnesAndDoesNotRepeatTheShownOne() {
    val room = Room(bins, milk).at(NOW)
    val waiting = room.turns.waiting.single()
    room.restart().at(NOW + MINUTE)
    assertEquals(waiting.id, room.banner)
    room.restart().at(NOW + 2 * MINUTE)
    assertNull(room.banner)
    assertEquals(setOf(moment(bins), moment(milk)), room.announced.toSet())
    assertEquals(2, room.announced.size)
  }

  @Test fun anAnswerToTheOneThatJustLeftNeverHidesTheNext() {
    val s = ReminderState(listOf(bins, milk).associateBy { it.id })
    val first = ReminderTurns().check(s, NOW)
    val answered = first.shown!!.moment
    val second = first.answered(answered, s, NOW + 1)
    assertEquals(first.waiting.single(), second.shown?.moment)
    assertSame("a second Dismiss of the first one", second, second.answered(answered, s, NOW + 2))
    val moved = second.shown!!.moment.let { it.copy(dueMs = it.dueMs - MINUTE) }
    assertSame("the same reminder at another time", second, second.answered(moved, s, NOW + 2))
    assertNull(second.answered(second.shown!!.moment, s, NOW + 3).shown)
  }

  @Test fun losingItsTimeEndsItToo() {
    val room = Room(bins).at(NOW).put(bins.copy(dueMs = null))
    assertNull(room.banner)
    assertEquals(1, room.announced.size)
  }

  @Test fun anotherTitleKeepsTheBannerAndIsNotAnnouncedAgain() {
    val room = Room(bins).at(NOW)
    val shown = room.turns.shown
    room.put(bins.copy(title = "Both bins out", seq = 2L)).at(NOW + MINUTE)
    assertSame(shown, room.turns.shown)
    assertEquals(1, room.announced.size)
  }

  @Test fun doneDeletedAndUnansweredOnesLeaveForGood() {
    listOf(bins.copy(done = true), bins.copy(deleted = true)).forEach { assertNull(Room(bins).at(NOW).put(it).banner) }
    val room = Room(bins).at(NOW).at(NOW + ReminderAlerts.SHOW_MS)
    assertEquals(bins.id, room.banner)
    room.at(NOW + ReminderAlerts.SHOW_MS + 1).at(NOW + 60 * MINUTE)
    assertNull(room.banner)
    assertEquals(1, room.announced.size)
  }

  @Test fun aRestartAnnouncesTheNewTimeButNotTheOldOneAgain() {
    val room = Room(bins).at(NOW).put(bins.copy(dueMs = NOW + 10 * MINUTE)).restart().at(NOW + MINUTE)
    assertNull(room.banner)
    room.restart().at(NOW + 12 * MINUTE)
    assertEquals("it came due while the Portal was starting", bins.id, room.banner)
    room.restart().at(NOW + 13 * MINUTE)
    assertNull(room.banner)
    assertEquals(listOf(moment(bins), moment(bins, NOW + 10 * MINUTE)), room.announced)
  }

  private companion object {
    const val MINUTE = 60_000L
  }
}
