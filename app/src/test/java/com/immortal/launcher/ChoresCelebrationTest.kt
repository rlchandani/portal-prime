/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.ChoreFixtures.KITCHEN
import com.immortal.launcher.ChoreFixtures.LIVING
import com.immortal.launcher.ChoreFixtures.MONDAY
import com.immortal.launcher.ChoreFixtures.tick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Kids who reach their goal together are cheered one after the other, with one chime at most. */
class ChoresCelebrationTest {
  private val zoe = ChoreFixtures.leo.copy(id = "kidzoe", name = "Zoe", goal = 2)
  private val zoesChore = ChoreFixtures.bed.copy(id = "chzoe", kid = "kidzoe")

  /** Mia and Zoe need 2 stars, Leo 3; one chore each is enough. */
  private val base = ChoreFixtures.state.let { s ->
    s.copy(kids = s.kids + listOf(ChoreFixtures.mia.copy(goal = 2), ChoreFixtures.leo.copy(goal = 3), zoe).associateBy { it.id },
        chores = s.chores + (zoesChore.id to zoesChore))
  }
  private val miaDone = tick(base, "chbed", "kidmia", MONDAY, "tick0001", KITCHEN)
  private val twoDone = tick(miaDone, "chtoys", "kidleo", MONDAY, "tick0002", KITCHEN)
  private val allDone = tick(twoDone, "chzoe", "kidzoe", MONDAY, "tick0003", KITCHEN)

  private var kids = setOf("kidmia", "kidleo", "kidzoe")
  private var timer: Runnable? = null
  private var chimes = 0
  private val turns = CheerTurns(later = { timer = it }, cancel = { timer = null }, live = { kids })

  private fun reach(before: ChoreState, after: ChoreState, here: Boolean = true) =
      turns.join(ChoresCelebration.cheers(before, after, MONDAY), mayChime = here) { chimes++ }

  private fun showing(): String? = turns.cheer.value?.name
  private fun seq(): Long = turns.cheer.value?.seq ?: error("no banner")
  private fun sixSecondsPass() {
    val due = timer ?: error("no turn is running")
    timer = null
    due.run()
  }

  @Test fun aPortalThatWasOfflineHearsOfTwoGoalsInOneChange() {
    // It has a tick of its own, so this is a real merge of two copies.
    val offline = tick(base, "chzoe", "kidzoe", MONDAY, "tick0009", LIVING)
    val merged = ChoreMerge.merge(offline, twoDone)
    assertEquals(listOf("kidleo", "kidmia"), ChoreBoard.goalsReached(offline, merged, MONDAY))
    assertEquals(listOf("Leo reached 3 ★!", "Mia reached 2 ★ — Movie night!"),
        ChoresCelebration.cheers(offline, merged, MONDAY).map { it.line })
  }

  @Test fun oneKidIsCheeredForOneTurn() {
    reach(base, miaDone)
    assertEquals("Mia", showing())
    sixSecondsPass()
    assertNull(showing())
    assertNull("no turn left running", timer)
    assertEquals(1, chimes)
  }

  @Test fun twoKidsHaveATurnEachAndOneChime() {
    reach(base, twoDone)
    assertEquals("Leo", showing())
    sixSecondsPass()
    assertEquals("Mia", showing())
    sixSecondsPass()
    assertNull(showing())
    assertEquals(1, chimes)
  }

  @Test fun aTapGoesToTheNextOfThreeKidsWhoGetsAFullTurn() {
    reach(base, allDone)
    turns.tapped(seq())
    assertEquals("Mia", showing())
    assertNotNull("Mia's own turn runs", timer)
    turns.tapped(seq())
    assertEquals("Zoe", showing())
    turns.tapped(seq())
    assertNull(showing())
    assertNull(timer)
    assertEquals(1, chimes)
  }

  @Test fun aTapThatComesTooLateDoesNotSkipTheNextKid() {
    reach(base, twoDone)
    val leos = seq()
    sixSecondsPass()
    turns.tapped(leos)
    assertEquals("Mia", showing())
  }

  @Test fun aThirdKidWhoReachesItMeanwhileJoinsTheRow() {
    reach(base, twoDone)
    reach(twoDone, allDone)
    assertEquals("Leo", showing())
    sixSecondsPass()
    assertEquals("Mia", showing())
    sixSecondsPass()
    assertEquals("Zoe", showing())
    sixSecondsPass()
    assertNull(showing())
    assertEquals(1, chimes)
  }

  @Test fun aKidDeletedWhileWaitingIsSkipped() {
    reach(base, allDone)
    kids = kids - "kidmia"
    sixSecondsPass()
    assertEquals("Zoe", showing())
  }

  @Test fun theBannerGoesWhenEveryoneWaitingWasDeleted() {
    reach(base, allDone)
    kids = emptySet()
    sixSecondsPass()
    assertNull(showing())
    assertNull(timer)
  }

  @Test fun aTickTakenBackAndMadeAgainGivesNoSecondTurn() {
    reach(base, twoDone)
    reach(base, twoDone)
    assertEquals("Leo", showing())
    sixSecondsPass()
    assertEquals("Mia", showing())
    sixSecondsPass()
    assertNull(showing())
    assertEquals(1, chimes)
  }

  @Test fun goalsFromOtherRoomsStaySilentUntilOneIsReachedHere() {
    reach(base, twoDone, here = false)
    assertEquals(0, chimes)
    reach(twoDone, allDone)
    assertEquals(1, chimes)
  }

  @Test fun theNextCelebrationChimesAgain() {
    reach(base, miaDone)
    sixSecondsPass()
    reach(base, miaDone)
    assertEquals(2, chimes)
  }
}
