/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.immortal.launcher.memory.InterestWidgets
import com.immortal.launcher.memory.InterestWidgetsHome.Snapshot
import com.immortal.launcher.memory.InterestWidgetsHome.SportsRead
import com.immortal.launcher.memory.MemoryFact
import com.immortal.launcher.memory.MemoryScope
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Nothing personal stays on Home once the people in front of it change. */
class PersonalAudienceTest {
  private val alex = WhosTherePerson("a", "Alex", WhosThereRole.ADULT, 0, 1L)
  private val sam = WhosTherePerson("b", "Sam", WhosThereRole.ADULT, 1, 1L)

  private fun audience(view: WhosThereView, guests: Boolean = false, people: List<WhosTherePerson> = listOf(alex, sam),
      kids: Boolean = false, learning: Boolean = true) = WhosThereHomeView.of(view, people, guests, kids, learning)

  private val shared = audience(WhosThereView.Shared)
  private val guests = audience(WhosThereView.Shared, guests = true)
  private val kids = audience(WhosThereView.Shared, kids = true)
  private val learningOff = audience(WhosThereView.Shared, learning = false)
  private val alone = audience(WhosThereView.Personal("a", othersNear = false))
  private val inDoubt = audience(WhosThereView.Personal("a", othersNear = false, confirm = true))
  private val joined = audience(WhosThereView.Personal("a", othersNear = true))
  private val other = audience(WhosThereView.Personal("b", othersNear = false))

  // --- the audience ---

  @Test fun everyChangeOfWhoMaySeeItIsAnotherAudience() {
    val both = audience(WhosThereView.Family(listOf("a", "b")))
    val all = listOf(shared, guests, kids, learningOff, alone, inDoubt, joined, other, both)
    assertEquals(all.size, all.distinct().size)
    assertNotEquals("now a teen", alone,
        audience(WhosThereView.Personal("a", othersNear = false), people = listOf(alex.copy(role = WhosThereRole.TEEN), sam)))
  }

  @Test fun whatDoesNotChangeTheAudienceIsTheSame() {
    assertEquals(alone, audience(WhosThereView.Personal("a", othersNear = false), people = listOf(alex.copy(colorIndex = 4), sam)))
  }

  @Test fun homeStillReadsWhoseItIs() {
    assertEquals(listOf("Alex"), joined.names)
    assertEquals(listOf(false, false, true), listOf(shared, guests, alone).map { it.personal })
  }

  // --- learned stocks, coins, news and teams ---

  /** Shows [before]'s interests, then changes to [after], whose own never arrive: what is left on the card? */
  private fun leftAfter(before: WhosThereHomeView, after: WhosThereHomeView): String? {
    var who by mutableStateOf(before)
    var answers = true
    var shown: String? = null
    HomeComposition().run({ shown = interestsOf(who, 0) { if (answers) "learned" else awaitCancellation() }.value }) { settle ->
      settle()
      assertEquals("learned", shown)
      answers = false
      who = after
      settle()
    }
    return shown
  }

  @Test fun anotherPersonClearsThem() = assertNull(leftAfter(alone, other))

  @Test fun someoneJoiningClearsThem() = assertNull(leftAfter(alone, joined))

  @Test fun isThisYouClearsThem() = assertNull(leftAfter(alone, inDoubt))

  @Test fun guestModeFromTheSharedHomeClearsThem() = assertNull(leftAfter(shared, guests))

  @Test fun kidsModeClearsThem() {
    assertNull(leftAfter(shared, kids))
    assertNull(leftAfter(alone, audience(WhosThereView.Personal("a", othersNear = false), kids = true)))
  }

  @Test fun learningSwitchedOffClearsThem() {
    assertNull(leftAfter(shared, learningOff))
    assertNull(leftAfter(alone, audience(WhosThereView.Personal("a", othersNear = false), learning = false)))
  }

  @Test fun notReadYetIsNotTheSameAsNothing() {
    var who by mutableStateOf(shared)
    var shown: Interests<String>? = null
    HomeComposition().run({
      val now = who
      shown = interestsOf<String>(now, 0) { if (now.guests) awaitCancellation() else null }
    }) { settle ->
      settle()
      assertEquals(Interests<String>(loading = false, value = null), shown)
      who = guests
      settle()
      assertEquals(Interests<String>(loading = true, value = null), shown)
    }
  }

  @Test fun theirOwnerComingBackAfterGuestsGetsThemAgain() {
    var who by mutableStateOf(alone)
    var shown: String? = null
    HomeComposition().run({
      val now = who
      shown = interestsOf(now, 0) { if (now.guests) null else now.names.single() }.value
    }) { settle ->
      settle()
      who = guests
      settle()
      assertNull(shown)
      who = alone
      settle()
      assertEquals("Alex", shown)
    }
  }

  @Test fun theSameAudienceNeitherBlanksNorLoadsAgain() {
    var who by mutableStateOf(alone)
    var loads = 0
    val seen = mutableListOf<String?>()
    HomeComposition().run({ seen += interestsOf(who, 0) { loads++; "learned" }.value }) { settle ->
      settle()
      seen.clear()
      who = audience(WhosThereView.Personal("a", othersNear = false), people = listOf(alex.copy(colorIndex = 4), sam))
      settle()
      assertEquals(1, loads)
      assertEquals(emptyList<String?>(), seen.filter { it == null })
    }
  }

  // --- the Sports card ---

  private fun snapshot(scope: MemoryScope, team: String) = Snapshot(scope, scope is MemoryScope.Household,
      InterestWidgets.Picks(teams = listOf(MemoryFact(team, MemoryFact.Kind.TEAM, team, firstSeenMs = 1L, lastSeenMs = 1L))))

  @Test fun anotherPersonNeverSeesTheScoresOfTheOneBefore() {
    var snap by mutableStateOf<Snapshot?>(snapshot(MemoryScope.Person("a"), "team-one"))
    var answers = true
    var shown: SportsRead? = null
    HomeComposition().run({ shown = sportsReadOf(snap) { if (answers) SportsRead(emptyList(), 1L) else awaitCancellation() } }) { settle ->
      settle()
      assertEquals(SportsRead(emptyList(), 1L), shown)
      answers = false
      snap = snapshot(MemoryScope.Person("b"), "team-two")
      settle()
      assertNull(shown)
    }
  }

  @Test fun theSamePersonKeepsTheScoresWhenAnotherTeamIsAdded() {
    var snap by mutableStateOf<Snapshot?>(snapshot(MemoryScope.Person("a"), "team-one"))
    var answers = true
    var shown: SportsRead? = null
    HomeComposition().run({ shown = sportsReadOf(snap) { if (answers) SportsRead(emptyList(), 1L) else awaitCancellation() } }) { settle ->
      settle()
      answers = false
      snap = snapshot(MemoryScope.Person("a"), "team-two")
      settle()
      assertEquals(SportsRead(emptyList(), 1L), shown)
    }
  }
}
