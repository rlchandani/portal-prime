package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** A child's own Home: every chore, an honest "all done", and the routines that matter now. */
class WhosThereKidDayTest {
  private val today = ChoreFixtures.MONDAY
  private val mia = ChoreFixtures.mia

  private fun chore(n: Int, needsOk: Boolean = false, schedule: ChoreSchedule = ChoreSchedule.Daily) =
      Chore("chore%02d".format(n), "Chore %02d".format(n), "bed", mia.id, 1, schedule, needsOk, seq = 1, by = ChoreFixtures.LIVING)

  private fun state(vararg chores: Chore) =
      ChoreState(kids = mapOf(mia.id to mia), chores = chores.associateBy { it.id })

  private fun chores(count: Int) = state(*Array(count) { chore(it + 1) })

  private fun ChoreState.ticked(n: Int, day: Int = today) =
      ChoreFixtures.tick(this, "chore%02d".format(n), mia.id, day, "tick%02d".format(n))

  private fun items(s: ChoreState, day: Int = today) = WhosThereKidDay.chores(s, day, mia.name)?.items ?: error("no row")

  private fun ids(items: List<ChoreBoard.Item>) = items.map { it.chore.id.removePrefix("chore").toInt() }

  private fun arranged(s: ChoreState) = items(s).let { WhosThereKidDay.arrange(it, WhosThereKidDay.order(it)) }

  @Test fun everyChoreIsListed() {
    for (count in listOf(0, 5, 6, 12)) assertEquals((1..count).toList(), ids(arranged(chores(count))))
  }

  @Test fun aDayWithoutChoresIsNotAllDone() {
    assertEquals(WhosThereKidDay.NO_CHORES, WhosThereKidDay.summary(items(chores(0))))
    val tuesdayOnly = state(chore(1, schedule = ChoreSchedule.Weekdays(setOf(2))))
    assertEquals(WhosThereKidDay.NO_CHORES, WhosThereKidDay.summary(items(tuesdayOnly)))
  }

  @Test fun allDoneOnlyWhenEveryChoreCounts() {
    val two = state(chore(1), chore(2, needsOk = true))
    assertEquals("2 to do", WhosThereKidDay.summary(items(two)))
    assertEquals("1 to do", WhosThereKidDay.summary(items(two.ticked(2))))
    val waiting = two.ticked(1).ticked(2)
    assertEquals(WhosThereKidDay.ALL_WAITING, WhosThereKidDay.summary(items(waiting)))
    val approved = ChoreFixtures.ok(ChoreOps.approve(waiting, "tick02", ChoreLimits.PHONE))
    assertEquals(WhosThereKidDay.ALL_DONE, WhosThereKidDay.summary(items(approved)))
  }

  @Test fun openThenWaitingThenDone() {
    val s = state(chore(1), chore(2, needsOk = true), chore(3), chore(4)).ticked(1).ticked(2)
    assertEquals(listOf(3, 4, 2, 1), ids(arranged(s)))
  }

  @Test fun aTapDoesNotMoveTheListUntilTheNextVisit() {
    val before = chores(3)
    val order = WhosThereKidDay.order(items(before))
    val after = before.ticked(1)
    assertEquals(listOf(1, 2, 3), ids(WhosThereKidDay.arrange(items(after), order)))
    assertEquals(listOf(2, 3, 1), ids(arranged(after)))
  }

  @Test fun aNewChoreGoesToTheEndAndARemovedOneLeavesNoHole() {
    val order = listOf("chore03", "chore99", "chore02")
    assertEquals(listOf(3, 2, 1), ids(WhosThereKidDay.arrange(items(chores(3)), order)))
  }

  @Test fun midnightStartsANewList() {
    val s = chores(2).ticked(1).ticked(2)
    assertEquals(WhosThereKidDay.ALL_DONE, WhosThereKidDay.summary(items(s)))
    assertEquals("2 to do", WhosThereKidDay.summary(items(s, today + 1)))
  }

  @Test fun aRemovedChildHasNoRow() {
    assertNull(WhosThereKidDay.chores(ChoreFixtures.ok(ChoreOps.deleteKid(chores(3), mia.id, "x")), today, mia.name))
    assertEquals(mia.id, WhosThereKidDay.chores(chores(1), today, " mIA ")?.kid?.id)
  }

  @Test fun moreCountsTheRowsNotWhollyInView() {
    assertEquals(2, WhosThereKidDay.hiddenBelow(total = 7, lastWhole = 4))
    assertEquals(0, WhosThereKidDay.hiddenBelow(total = 7, lastWhole = 6))
    assertEquals(7, WhosThereKidDay.hiddenBelow(total = 7, lastWhole = -1))
    assertEquals(0, WhosThereKidDay.hiddenBelow(total = 0, lastWhole = -1))
  }

  @Test fun talkBackSaysWhatAChoreWaitsFor() {
    val s = state(chore(1), chore(2, needsOk = true), chore(3)).ticked(1).ticked(2)
    assertEquals(listOf("Chore 01, 1 star, done", "Chore 02, 1 star, waiting for a parent", "Chore 03, 1 star, to do"),
        items(s).map(WhosThereKidDay::spoken))
  }

  @Test fun aTapThatDidNotSaveSaysSo() {
    val ticked = chores(1).ticked(1)
    val problems = mutableListOf<String>()
    val message = WhosThereKidDay.tapMessage({ what, _ -> problems += what }) {
      ChoreOps.tick(ticked, "chore01", mia.id, today, "other", ChoreFixtures.KITCHEN)
    }
    assertEquals("That one's already done", message)
    assertEquals(listOf("refused: already_done"), problems)
    assertEquals(ChoreTapFeedback.TRY_AGAIN, WhosThereKidDay.tapMessage { throw IOException("disk") })
    assertNull(WhosThereKidDay.tapMessage { ChoreOps.tick(chores(1), "chore01", mia.id, today, "t1", ChoreFixtures.LIVING) })
  }

  // --- Routines ---

  private val mon = RoutineFixtures.MON
  private fun routine(id: String, hour: Int, kids: List<String> = emptyList(), days: List<Boolean> = List(7) { true }) =
      RoutineFixtures.bedtime().copy(id = id, name = id, kids = kids, days = days, start = hour * 60, end = hour * 60 + 30)

  private fun ended(id: String, hour: Int) = id to RoutineRun(id, mon, RoutineFixtures.at(mon, hour, 0),
      RoutineFixtures.at(mon, hour, 30), RunStatus.DONE, RoutineFixtures.at(mon, hour, 20), "done")

  private val four = RoutineFixtures.doc(routine("wake", 7), routine("lunch", 12), routine("tidy", 17), routine("bed", 20))
  private val threeEnded = mapOf(ended("wake", 7), ended("lunch", 12), ended("tidy", 17))

  private fun shown(doc: RoutineDoc, runs: Map<String, RoutineRun>, now: Long) =
      WhosThereKidDay.routines(doc, runs, now, "Maya").map { it.routine.id }

  @Test fun theBedtimeRoutineShowsInTheEvening() {
    assertEquals(listOf("bed", "tidy", "lunch"), shown(four, threeEnded, RoutineFixtures.at(mon, 19, 0)))
  }

  @Test fun theRunningRoutineIsFirstAndTheOnlyOneToTap() {
    val now = RoutineFixtures.at(mon, 12, 10)
    val run = RoutineRun("lunch", mon, RoutineFixtures.at(mon, 12, 0), RoutineFixtures.at(mon, 12, 30),
        ticks = mapOf(RoutineRunLogic.ALL to listOf("c0", "c1")))
    val rows = WhosThereKidDay.routines(four, mapOf(ended("wake", 7), "lunch" to run), now, "Maya")
    assertEquals(listOf("lunch", "tidy", "bed"), rows.map { it.routine.id })
    assertEquals(listOf(true, false, false), rows.map { it.live })
    assertEquals(2, rows[0].done)
  }

  @Test fun whatEndedTodayComesBeforeTomorrow() {
    val doc = RoutineFixtures.doc(routine("wake", 7), routine("missed", 9), routine("tidy", 17))
    assertEquals(listOf("tidy", "wake", "missed"),
        shown(doc, mapOf(ended("wake", 7), ended("tidy", 17)), RoutineFixtures.at(mon, 19, 0)))
  }

  @Test fun atMidnightTheMorningIsNextAgain() {
    assertEquals(listOf("bed", "tidy", "lunch"), shown(four, threeEnded, RoutineFixtures.at(mon, 19, 59)))
    val next = WhosThereKidDay.routines(four, threeEnded, RoutineFixtures.at(mon + 1, 0, 0), "Maya")
    assertEquals(listOf("wake", "lunch", "tidy"), next.map { it.routine.id })
    assertTrue(next.all { it.status.text.startsWith("Today") })
  }

  @Test fun onlyTheirOwnRoutinesThatAreSwitchedOn() {
    val doc = RoutineFixtures.doc(routine("hers", 7, listOf("maya")), routine("his", 8, listOf("leo")),
        routine("off", 9).copy(enabled = false), routine("everyone", 10))
    val now = RoutineFixtures.at(mon, 6, 0)
    assertEquals(listOf("hers", "everyone"), shown(doc, emptyMap(), now))
    val stranger = WhosThereKidDay.routines(doc, emptyMap(), now, "Nobody")
    assertEquals(listOf("everyone"), stranger.map { it.routine.id })
    assertFalse(stranger.any { it.live })
    assertTrue(stranger.all { it.done == 0 })
  }
}
