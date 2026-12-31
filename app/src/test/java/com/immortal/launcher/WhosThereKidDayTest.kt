package com.immortal.launcher

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito
import java.io.File
import java.io.IOException

/** A child's own Home: every chore, an honest "all done", and the routines that matter now. */
class WhosThereKidDayTest {
  @get:Rule val folder = TemporaryFolder()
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
    assertEquals(WhosThereKidDay.WAITING, WhosThereKidDay.summary(items(waiting)))
    val approved = ChoreFixtures.ok(ChoreOps.approve(waiting, "tick02", ChoreLimits.PHONE))
    assertEquals(WhosThereKidDay.ALL_DONE, WhosThereKidDay.summary(items(approved)))
  }

  /** The Chores card on Home follows the same rule as a child's own Home. */
  @Test fun theHomeCardCheersOnlyWhenNothingWaitsForAParent() {
    fun line(s: ChoreState) = ChoreBoard.finishedLine(items(s))
    val two = state(chore(1), chore(2, needsOk = true))
    assertNull("a free day has its own words", line(chores(0)))
    assertNull(line(two))
    assertNull("one still open", line(two.ticked(2)))
    val waiting = two.ticked(1).ticked(2)
    assertEquals("All done. Waiting for a parent's OK", line(waiting))
    assertEquals("All done today. Great job!", line(ChoreFixtures.ok(ChoreOps.approve(waiting, "tick02", ChoreLimits.PHONE))))
    assertEquals("no OK needed", "All done today. Great job!", line(chores(2).ticked(1).ticked(2)))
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

  @Test fun aNewVisitDayOrChildSortsAgainAndNothingElseDoes() {
    val visits = WhosThereKidDay.VisitOrder()
    fun shown(s: ChoreState, day: Int, visit: Int, kid: String = mia.id) = ids(visits.arrange(kid, day, visit, items(s, day)))
    val before = chores(3)
    val after = before.ticked(1)
    assertEquals(listOf(1, 2, 3), shown(before, today, 1))
    assertEquals(listOf(1, 2, 3), shown(after, today, 1))
    assertEquals(listOf(2, 3, 1), shown(after, today, 2))
    assertEquals("Taken back in the same visit", listOf(2, 3, 1), shown(before, today, 2))
    assertEquals(listOf(1, 2, 3), shown(after, today + 1, 2))
    assertEquals(listOf(1, 3, 2), shown(before.ticked(2, today + 1), today + 1, 2, kid = "another"))
  }

  @Test fun eachChildSeesTheirOwnChoresAndAnyoneChoresNobodyTook() {
    val leo = ChoreFixtures.leo
    val s = ChoreState(listOf(mia, leo).associateBy { it.id }, listOf(chore(1), chore(2).copy(kid = leo.id), chore(3).copy(kid = null),
        chore(4).copy(kid = null)).associateBy { it.id })
    fun row(state: ChoreState, name: String) = WhosThereKidDay.chores(state, today, name)?.items ?: error("no row")
    assertEquals(listOf(1, 3, 4), ids(row(s, "Mia")))
    assertEquals(listOf(2, 3, 4), ids(row(s, "Leo")))

    val taken = ChoreFixtures.tick(s, "chore03", leo.id, today, "leos")
    assertEquals("Leo took it", listOf(1, 4), ids(WhosThereKidDay.arrange(row(taken, "Mia"), WhosThereKidDay.order(row(s, "Mia")))))
    assertEquals("2 to do", WhosThereKidDay.summary(row(taken, "Mia")))
    assertEquals(listOf(2, 4, 3), ids(row(taken, "Leo").let { WhosThereKidDay.arrange(it, WhosThereKidDay.order(it)) }))
  }

  @Test fun aTapOnAnApprovedChoreSaysTheParentSaidYes() {
    val waiting = state(chore(1, needsOk = true)).ticked(1)
    assertNull("A waiting one can be taken back", WhosThereKidDay.tapMessage { ChoreOps.undo(waiting, "tick01", ChoreFixtures.LIVING) })
    val approved = ChoreFixtures.ok(ChoreOps.approve(waiting, "tick01", ChoreLimits.PHONE))
    assertEquals(WhosThereKidDay.PARENT_SAID_YES,
        WhosThereKidDay.tapMessage { ChoreOps.undo(approved, "tick01", ChoreFixtures.LIVING) })
  }

  @Test fun choresThatCouldNotBeReadAreNotCalledMissing() {
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(folder.root)
    assertFalse(ChoreStore.lostSome(context))
    assertTrue(WhosThereKidDay.noChild("Mia", ChoreStore.lostSome(context)).startsWith("Add Mia to Chores"))
    File(folder.root, "household_chores.json.unreadable").writeText("{")
    assertTrue(ChoreStore.lostSome(context))
    assertTrue(WhosThereKidDay.noChild("Mia", ChoreStore.lostSome(context)).startsWith("Some saved chores couldn't be read"))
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
      WhosThereKidDay.routines(doc, runs, now, "Maya", false).map { it.routine.id }

  @Test fun theBedtimeRoutineShowsInTheEvening() {
    assertEquals(listOf("bed", "tidy", "lunch"), shown(four, threeEnded, RoutineFixtures.at(mon, 19, 0)))
  }

  @Test fun theRunningRoutineIsFirstAndTheOnlyOneToTap() {
    val now = RoutineFixtures.at(mon, 12, 10)
    val run = RoutineRun("lunch", mon, RoutineFixtures.at(mon, 12, 0), RoutineFixtures.at(mon, 12, 30),
        ticks = mapOf(RoutineRunLogic.ALL to listOf("c0", "c1")))
    val rows = WhosThereKidDay.routines(four, mapOf(ended("wake", 7), "lunch" to run), now, "Maya", false)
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
    val next = WhosThereKidDay.routines(four, threeEnded, RoutineFixtures.at(mon + 1, 0, 0), "Maya", false)
    assertEquals(listOf("wake", "lunch", "tidy"), next.map { it.routine.id })
    assertTrue(next.all { it.status.text.startsWith("Today") })
  }

  @Test fun theirRoutinesFollowTheHouseholdsClock() {
    val now = RoutineFixtures.at(mon, 19, 0)
    fun texts(use24: Boolean) = WhosThereKidDay.routines(four, threeEnded, now, "Maya", use24).map { it.status.text }
    assertEquals(listOf("Today, 8:00 PM", "Done at 5:20 PM", "Done at 12:20 PM"), texts(false))
    assertEquals(listOf("Today, 20:00", "Done at 17:20", "Done at 12:20"), texts(true))
  }

  @Test fun onlyTheirOwnRoutinesThatAreSwitchedOn() {
    val doc = RoutineFixtures.doc(routine("hers", 7, listOf("maya")), routine("his", 8, listOf("leo")),
        routine("off", 9).copy(enabled = false), routine("everyone", 10))
    val now = RoutineFixtures.at(mon, 6, 0)
    assertEquals(listOf("hers", "everyone"), shown(doc, emptyMap(), now))
    val stranger = WhosThereKidDay.routines(doc, emptyMap(), now, "Nobody", false)
    assertEquals(listOf("everyone"), stranger.map { it.routine.id })
    assertFalse(stranger.any { it.live })
    assertTrue(stranger.all { it.done == 0 })
  }
}
