/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Restoring what was deleted here by accident: it stays on every Portal, and nothing newer is lost for it. */
class BroughtBackTest {
  private val now = ReminderFixtures.NOW
  private val milk = HouseholdListText.idFor("Milk")
  private val savedList = listOf("Milk", "Bread").fold(HouseholdListState()) { s, text ->
    HouseholdListOps.add(s, text, "Kitchen", now - 60_000L).state
  }

  private fun ok(r: ReminderResult): ReminderState = (r as ReminderResult.Ok).state
  private fun chore(r: ChoreResult): ChoreState = (r as ChoreResult.Ok).state
  private fun deleted(s: ReminderState, id: String): ReminderState = ok(ReminderOps.delete(s, id, "living", now - 1_000L))
  private fun back(saved: ReminderState, here: ReminderState) = BroughtBack.reminders(saved, here, "kitchen", now)

  @Test fun aDeletedReminderIsLiveOnBothPortalsAfterTheyMeet() {
    val saved = ReminderFixtures.state
    val both = deleted(saved, "rbins0001")
    assertTrue("As the backup alone has it, it is deleted again",
        ReminderMerge.merge(saved, both).reminders.getValue("rbins0001").deleted)
    val back = back(saved, both)
    assertEquals(1, back.count)
    val met = ReminderMerge.merge(both, back.state)
    assertEquals(met, ReminderMerge.merge(back.state, both))
    val bins = met.reminders.getValue("rbins0001")
    assertEquals(ReminderFixtures.bins.copy(seq = 1_002, by = "kitchen"), bins)
    assertEquals("The others keep their version", saved.reminders - "rbins0001", back.state.reminders - "rbins0001")
  }

  @Test fun aReminderComesBackAsItWasWhenItWasDeleted() {
    val saved = ReminderFixtures.state
    val moved = saved.copy(reminders = saved.reminders + ("rmilk0001" to ReminderFixtures.milk.copy(title = "Oat milk",
        person = ReminderFixtures.arjun.id, personName = "Arjun", private = true, seq = 5)))
    val milk = back(saved, deleted(moved, "rmilk0001")).state.reminders.getValue("rmilk0001")
    assertEquals("Oat milk", milk.title)
    assertTrue("Made private since", milk.private)
    assertEquals("Its owner now, not the one in the backup", ReminderFixtures.arjun.id, milk.person)
    assertEquals(1_006L, milk.seq)
  }

  @Test fun aDoneReminderStaysDoneAndOneClearedAwayStaysAway() {
    val saved = ReminderFixtures.state
    val done = ok(ReminderOps.setDone(saved, "rmilk0001", true, "living", now - 5_000L))
    assertTrue(back(saved, deleted(done, "rmilk0001")).state.reminders.getValue("rmilk0001").done)
    val longAgo = now - ReminderLimits.DONE_KEEP_MS - 1
    val cleared = ReminderOps.prune(ok(ReminderOps.setDone(saved, "rmilk0001", true, "living", longAgo)), now)
    assertTrue(cleared.reminders.getValue("rmilk0001").deleted)
    assertEquals(0, back(saved, cleared).count)
  }

  /** A deletion goes further than the changes it didn't know of, so a backup with those needs the next version too. */
  @Test fun whatTheBackupHasFromAnotherPortalComesBackForGoodAndAsPrivateAsThere() {
    val gone = deleted(ReminderFixtures.state, "rbins0001")
    val theirs = ReminderFixtures.bins.copy(person = ReminderFixtures.maya.id, personName = "Maya", private = true, seq = 9, by = "zzz")
    val saved = ReminderFixtures.state.copy(reminders = ReminderFixtures.state.reminders + ("rbins0001" to theirs))
    assertTrue("as the backup has it, it stays deleted", ReminderMerge.merge(saved, gone).reminders.getValue("rbins0001").deleted)
    val back = back(saved, gone)
    assertEquals(1, back.count)
    for (met in listOf(ReminderMerge.merge(gone, back.state), ReminderMerge.merge(back.state, gone))) {
      val bins = met.reminders.getValue("rbins0001")
      assertFalse(bins.deleted)
      assertTrue("private in the backup", bins.private)
      assertEquals(ReminderFixtures.maya.id, bins.person)
    }
  }

  @Test fun anOldPublicCopyNeverBeatsOneMadePrivateSince() {
    val saved = ReminderFixtures.state
    val milk = saved.reminders.getValue("rmilk0001")
    val draft = ReminderDraft(milk.title, milk.person, milk.personName, milk.dueMs, private = true)
    val private = ok(ReminderOps.edit(saved, milk.id, draft, "aaa", now))
    val restored = listOf(saved, back(saved, deleted(saved, milk.id)).state, back(saved, private).state,
        back(saved, deleted(private, milk.id)).state)
    for ((i, mine) in restored.withIndex()) for (met in listOf(ReminderMerge.merge(mine, private), ReminderMerge.merge(private, mine)))
      assertTrue("$i", met.reminders.getValue(milk.id).private)
  }

  /** A, B and C hold it public; C makes it private, and only A hears of it before C goes offline. */
  @Test fun aRestoreNeverShowsWhatAnotherPortalMadePrivate() {
    val milk = ReminderFixtures.milk.copy(seq = 5)
    val public = ReminderState(mapOf(milk.id to milk))
    val backup = ReminderState(mapOf(milk.id to milk.copy(title = "Milk", seq = 4)))
    val draft = ReminderDraft("Milk for the surprise", milk.person, milk.personName, null, private = true)
    val c = ok(ReminderOps.edit(public, milk.id, draft, "cellar", now))
    val heard = ReminderMerge.merge(public, c)
    fun restoredOnA(bring: Boolean) = BroughtBack.stillPrivate(
        if (bring) BroughtBack.reminders(backup, heard, "attic", now).state else backup, heard, "attic")
    val b = ok(ReminderOps.setDone(public, milk.id, true, "bedroom", now))
    for (bring in listOf(false, true)) {
      val a = restoredOnA(bring)
      assertTrue(a.reminders.getValue(milk.id).let { it.seq > c.reminders.getValue(milk.id).seq && it.by == "attic" })
      val met = ReminderMerge.merge(a, b)
      assertEquals("whoever asks", met, ReminderMerge.merge(b, a))
      for ((name, third) in mapOf("C is back" to c, "C was reset" to ReminderState())) {
        val all = ReminderMerge.merge(met, third)
        assertEquals(all, ReminderMerge.merge(third, met))
        for (r in listOf(met, all).map { it.reminders.getValue(milk.id) }) {
          assertTrue("$name, $bring", r.private)
          assertEquals("nothing C wrote is lost", "Milk for the surprise", r.title)
        }
      }
      assertTrue("restored twice", BroughtBack.stillPrivate(backup, met, "attic").reminders.getValue(milk.id).private)
    }
  }

  private val milk1 = ReminderFixtures.milk.copy(private = true, seq = 1_000_005)
  private fun one(r: Reminder) = ReminderState(mapOf(r.id to r))
  private fun edited(s: ReminderState, by: String, person: WhosTherePerson = ReminderFixtures.maya, private: Boolean = true) =
      ok(ReminderOps.edit(s, milk1.id, ReminderDraft(milk1.title, person.id, person.name, null, private), by, now))

  /** Private in the backup, public on purpose since (all B knows), and private again (only A heard it from C). */
  @Test fun anOlderPrivateCopyInTheBackupDoesNotOpenItAgain() {
    val backup = one(milk1)
    val b = edited(backup, "bedroom", private = false)
    val c = edited(b, "cellar")
    for (restored in listOf(backup, BroughtBack.reminders(backup, c, "attic", now).state)) {
      val a = BroughtBack.stillPrivate(restored, c, "attic")
      for (met in listOf(ReminderMerge.merge(a, b), ReminderMerge.merge(b, a), ReminderMerge.merge(ReminderMerge.merge(a, b), c)))
        assertTrue(met.reminders.getValue(milk1.id).private)
    }
  }

  @Test fun aPrivateReminderGivenToSomebodyElseDoesNotGoBackToTheOldOwner() {
    val backup = one(milk1)
    val c = edited(backup, "cellar", person = ReminderFixtures.arjun)
    val a = BroughtBack.stillPrivate(backup, c, "attic")
    for (s in listOf(a, ReminderMerge.merge(a, backup), ReminderMerge.merge(a, c), ReminderMerge.merge(c, a))) {
      val r = s.reminders.getValue(milk1.id)
      assertEquals(ReminderFixtures.arjun.id, r.person)
      assertTrue(r.private)
    }
  }

  @Test fun aNewerPrivateCopyIsRestoredAndAnUnchangedOneKeepsItsVersion() {
    val newer = edited(one(milk1), "cellar", person = ReminderFixtures.arjun)
    assertEquals(newer, BroughtBack.stillPrivate(newer, one(milk1), "attic"))
    assertEquals(one(milk1), BroughtBack.stillPrivate(one(milk1), one(milk1), "attic"))
  }

  @Test fun aPrivateReminderDeletedElsewhereStaysDeletedAfterARestore() {
    val saved = ReminderFixtures.state
    val milk = saved.reminders.getValue("rmilk0001")
    val private = ok(ReminderOps.edit(saved, milk.id, ReminderDraft(milk.title, milk.person, milk.personName, null, true), "cellar", now))
    val gone = ok(ReminderOps.delete(private, milk.id, "cellar", now))
    val a = BroughtBack.stillPrivate(saved, gone, "attic")
    assertFalse("live here again", a.reminders.getValue(milk.id).deleted)
    assertTrue(a.reminders.getValue(milk.id).private)
    val b = ok(ReminderOps.setDone(saved, milk.id, true, "bedroom", now))
    assertTrue("no public copy beats it", ReminderMerge.merge(a, b).reminders.getValue(milk.id).private)
    for (met in listOf(ReminderMerge.merge(a, gone), ReminderMerge.merge(gone, a))) assertTrue(met.reminders.getValue(milk.id).deleted)
  }

  @Test fun whatWasNotDeletedHereKeepsItsVersion() {
    val saved = ReminderFixtures.state
    val here = ok(ReminderOps.setDone(saved, "rmilk0001", true, "living", now))
    assertEquals("Changed", BroughtBack.Result(saved, 0), back(saved, here))
    assertEquals("Unknown here", BroughtBack.Result(saved, 0), back(saved, ReminderState()))
    val gone = deleted(saved, "rmilk0001")
    assertEquals("Deleted in the backup too", BroughtBack.Result(gone, 0), back(gone, gone))
    val newer = saved.copy(reminders = saved.reminders.mapValues { it.value.copy(seq = 2_000) })
    assertEquals("The backup has it newer", BroughtBack.Result(newer, 0), back(newer, gone))
  }

  /** A third Portal, off so far, still has the deletion when it meets this one after the second restore. */
  @Test fun restoredTwiceItStillWinsOverADeletionAnotherPortalHolds() {
    val saved = ReminderFixtures.state
    val theirs = deleted(saved, "rbins0001")
    val once = back(saved, theirs).state
    val twice = back(saved, once)
    assertEquals(BroughtBack.Result(once, 0), twice)
    assertFalse(ReminderMerge.merge(theirs, twice.state).reminders.getValue("rbins0001").deleted)

    val chores = ChoreFixtures.state
    val noKid = chore(ChoreOps.deleteKid(chores, ChoreFixtures.mia.id, ChoreFixtures.LIVING))
    val choresOnce = BroughtBack.chores(chores, noKid, ChoreFixtures.KITCHEN).state
    val choresTwice = BroughtBack.chores(chores, choresOnce, ChoreFixtures.KITCHEN)
    assertEquals(BroughtBack.Result(choresOnce, 0), choresTwice)
    val met = ChoreMerge.merge(noKid, choresTwice.state)
    assertFalse(met.kids.getValue(ChoreFixtures.mia.id).deleted)
    assertFalse(met.chores.getValue(ChoreFixtures.bed.id).deleted)

    val noMilk = HouseholdListOps.remove(savedList, milk, "Living", now).state
    val listOnce = BroughtBack.list(savedList, noMilk, "Kitchen", now).state
    val listTwice = BroughtBack.list(savedList, listOnce, "Kitchen", now)
    assertEquals(BroughtBack.Result(listOnce, 0), listTwice)
    assertEquals(2, HouseholdListMerge.merge(noMilk, listTwice.state).live().size)
  }

  @Test fun aKidComesBackWithTheChores() {
    val saved = ChoreFixtures.state
    val kid = ChoreFixtures.mia.id
    val theirs = saved.chores.values.filter { it.kid == kid && !it.deleted }.map { it.id }
    val here = chore(ChoreOps.deleteKid(saved, kid, ChoreFixtures.LIVING))
    val back = BroughtBack.chores(saved, here, ChoreFixtures.KITCHEN)
    assertEquals(1 + theirs.size, back.count)
    val met = ChoreMerge.merge(here, back.state)
    assertFalse(met.kids.getValue(kid).deleted)
    assertTrue(theirs.all { !met.chores.getValue(it).deleted })
    assertEquals(saved.ticks, met.ticks)
  }

  @Test fun aChoreOfAKidWhoIsGoneStaysDeleted() {
    val state = ChoreFixtures.state
    val chore = state.chores.values.first { it.kid == ChoreFixtures.mia.id && !it.deleted }
    val saved = state.copy(chores = state.chores + (chore.id to chore.copy(kid = null)))
    val here = chore(ChoreOps.deleteKid(state.copy(chores = state.chores + (chore.id to chore.copy(seq = chore.seq + 1))),
        ChoreFixtures.mia.id, ChoreFixtures.LIVING))
    val without = saved.copy(kids = here.kids)
    assertFalse(BroughtBack.chores(without, here, ChoreFixtures.KITCHEN).state.chores.getValue(chore.id).seq > chore.seq + 1)
  }

  @Test fun aChoreMovedToAChildAddedSinceIsCountedAsLeft() {
    val saved = ChoreFixtures.state
    val added = ChoreFixtures.leo.copy(id = "kidnew", name = "Nia")
    val moved = saved.copy(kids = saved.kids + (added.id to added),
        chores = saved.chores + (ChoreFixtures.bed.id to ChoreFixtures.bed.copy(kid = added.id, seq = 2)))
    val here = chore(ChoreOps.deleteChore(moved, ChoreFixtures.bed.id, ChoreFixtures.LIVING))
    assertEquals(BroughtBack.Result(saved, 0, left = 1), BroughtBack.chores(saved, here, ChoreFixtures.KITCHEN))
  }

  @Test fun aRemovedItemIsOnBothListsAfterTheyMeet() {
    val both = HouseholdListOps.remove(savedList, milk, "Living", now).state
    val back = BroughtBack.list(savedList, both, "Kitchen", now - 5_000L) // this clock is behind
    assertEquals(1, back.count)
    val met = HouseholdListMerge.merge(both, back.state)
    assertEquals(met, HouseholdListMerge.merge(back.state, both))
    assertEquals(setOf("Milk", "Bread"), met.live().map { it.text.value }.toSet())
    assertTrue("As the backup alone has it, it is removed again", HouseholdListMerge.merge(both, savedList).live().size == 1)
  }

  @Test fun anItemRenamedBeforeItWasRemovedKeepsItsNewName() {
    val renamed = HouseholdListOps.rename(savedList, milk, "Oat milk", "Living", now - 2_000L).state
    val here = HouseholdListOps.remove(renamed, milk, "Living", now - 1_000L).state
    assertEquals("Oat milk", BroughtBack.list(savedList, here, "Kitchen", now).state.items.getValue(milk).text.value)
    assertEquals(BroughtBack.Result(savedList, 0), BroughtBack.list(savedList, renamed, "Kitchen", now))
  }
}
