/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.memory

import com.immortal.launcher.memory.MemoryFixtures.NOW
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The in-memory profiles: one debounced write, Forget at once, failed writes retried, Forget all. */
class MemoryRuntimeTest {
  private val store = MemoryFixtures.FakeStore()
  private val house = MemoryScope.Household
  private val amd = MemoryFixtures.dictionary.lookup("AMD").single()

  private fun remember() = store.runtime.update(house) {
    MemoryLearner.confirm(it, amd, Evidence.Source.EXPLICIT, null, "Kitchen", NOW)
  }

  @Test fun manyChangesMakeOneScheduledWrite() {
    remember()
    remember()
    store.runtime.recordUsage { it.record(house, "jarvis", NOW, ZoneOffset.UTC) }
    assertEquals(1, store.scheduled.size)
    assertEquals(0, store.saves)
    store.runTimers()
    assertEquals(1, store.saves)
    assertEquals(1, store.usage.buckets.size)
  }

  @Test fun forgetIsWrittenAtOnce() {
    store.runtime.update(house, immediate = true) { MemoryLearner.forget(it, setOf("ticker:AMD"), NOW) }
    assertEquals(1, store.saves)
  }

  @Test fun aFailedWriteIsTriedAgain() {
    store.failSaves = true
    remember()
    store.runTimers()
    store.failSaves = false
    remember()
    store.runTimers()
    assertTrue(store.saved.containsKey(house))
  }

  @Test fun forgetAllForAScopeLeavesOnlyItsTombstoneAndDropsItsCounts() {
    remember()
    store.runtime.recordUsage { it.record(house, "jarvis", NOW, ZoneOffset.UTC) }
    store.runTimers()
    assertTrue(store.runtime.forgetScope(house))
    assertEquals(MemoryProfile(house, pausedMs = NOW, forgotAllMs = NOW), store.saved[house])
    assertTrue(store.usage.buckets.isEmpty())
    assertTrue(store.runtime.profile(house).facts.isEmpty())
  }

  /** Runs [forget] on another thread while a write of what was remembered is under way, and finishes both. */
  private fun forgetDuringAWrite(forget: () -> Unit) {
    remember()
    var forgetting: Thread? = null
    store.whileSaving = { forgetting = thread { forget() }.also { it.join(300) } }
    store.runTimers()
    checkNotNull(forgetting).join(10_000)
  }

  @Test fun aWriteUnderWayDoesNotBringBackAForgottenScope() {
    forgetDuringAWrite { store.runtime.forgetScope(house) }
    assertTrue(store.saved.getValue(house).facts.isEmpty())
  }

  @Test fun aScopeForgottenOnTheMainThreadIsGoneAtOnceAndFromTheDiskWithTheNextFlush() {
    remember()
    store.runtime.recordUsage { it.record(house, "jarvis", NOW, ZoneOffset.UTC) }
    store.runTimers()
    val saves = store.saves
    store.runtime.forgetScopeInMemory(house)
    assertTrue(store.runtime.profile(house).facts.isEmpty())
    assertEquals("nothing is written on this thread", saves, store.saves)
    store.runtime.flush()
    assertEquals(MemoryProfile(house, pausedMs = NOW, forgotAllMs = NOW), store.saved[house])
    assertTrue(store.usage.buckets.isEmpty())
  }

  @Test fun aWriteUnderWayDoesNotBringBackAScopeForgottenInMemory() {
    forgetDuringAWrite { store.runtime.forgetScopeInMemory(house) }
    store.runtime.flush()
    assertTrue(store.saved.getValue(house).facts.isEmpty())
  }

  @Test fun aWriteUnderWayDoesNotSurviveForgettingEverything() {
    forgetDuringAWrite { store.runtime.forgetAll() }
    assertTrue(store.saved.isEmpty())
  }

  @Test fun chipFeedbackIsWrittenWithTheNextWriteAndForgottenWithItsScope() {
    val alex = MemoryScope.Person("p1")
    store.runtime.recordFeedback { it.with(house, "screen:music", ForYouFeedback.Kind.NEVER, NOW) }
    store.runtime.recordFeedback { it.with(alex, "screen:music", ForYouFeedback.Kind.NEVER, NOW) }
    assertTrue(store.feedback.events.isEmpty())
    store.runTimers()
    assertEquals(2, store.feedback.events.size)
    assertTrue(store.runtime.forgetScope(house))
    assertEquals(listOf(alex.token), store.feedback.events.map { it.scope })
    assertTrue(store.runtime.forgetAll())
    assertTrue(store.runtime.feedback().events.isEmpty())
  }

  @Test fun dontSuggestIsWrittenAtOnce() {
    store.runtime.recordFeedback(immediate = true) { it.with(house, "app:a", ForYouFeedback.Kind.NEVER, NOW) }
    assertTrue(store.feedback.suppressed(house, "app:a"))
  }

  // --- files that can't be read at first ---------------------------------------------------------------

  private val gsw = "team:nba.gsw"

  /** What an earlier run saved. */
  private fun savedBefore() {
    store.saved[house] = MemoryLearner.confirm(MemoryProfile(house), amd, Evidence.Source.EXPLICIT, null, "Kitchen", NOW)
    store.usage = UsageCounts().record(house, "jarvis", NOW, ZoneOffset.UTC)
    store.feedback = ForYouFeedback().with(house, "app:a", ForYouFeedback.Kind.NEVER, NOW)
    store.unreadable = true
  }

  @Test fun nothingIsWrittenOverAFileThatCouldNotBeReadAndItsContentComesBack() {
    savedBefore()
    val before = store.saved[house]
    assertTrue(store.runtime.profile(house).facts.isEmpty())
    store.runtime.update(house) { MemoryLearner.forget(it, setOf(gsw), NOW) }
    store.runtime.recordUsage { it.record(house, "music", NOW, ZoneOffset.UTC) }
    store.runtime.recordFeedback(immediate = true) { it.with(house, "app:b", ForYouFeedback.Kind.NEVER, NOW) }
    store.runTimers()
    assertEquals(0, store.saves)
    assertEquals(before, store.saved[house])
    assertEquals(1, store.usage.buckets.size)
    assertEquals(1, store.feedback.events.size)
    store.unreadable = false
    store.runTimers() // it kept trying by itself
    val ids = store.saved.getValue(house).facts.map { it.id }.toSet()
    assertEquals("both the old and the new", setOf(amd.factId, gsw), ids)
    assertTrue(store.runtime.feedback().suppressed(house, "app:a"))
  }

  @Test fun thereIsNoUndoToAProfileThatWasNotRead() {
    savedBefore()
    assertEquals(null, store.runtime.snapshot(house))
    val before = store.runtime.revision.value
    store.unreadable = false
    assertEquals(listOf(amd.factId), store.runtime.snapshot(house)?.facts?.map { it.id })
    assertEquals("the screen hears of it", before + 1, store.runtime.revision.value)
  }

  @Test fun aFailedForgetIsWrittenWithoutAnotherChange() {
    remember()
    store.runTimers()
    store.failSaves = true
    store.runtime.forgetScope(house)
    store.runTimers()
    store.failSaves = false
    store.runTimers()
    assertTrue(store.saved.getValue(house).facts.isEmpty())
  }

  @Test fun forgetAllWhileTheCountsCannotBeReadIsNotReportedDoneAndFollowsLater() {
    savedBefore()
    assertEquals(false, store.runtime.forgetScope(house))
    store.unreadable = false
    assertTrue(store.runtime.usage().buckets.isEmpty())
    assertTrue(store.runtime.feedback().events.isEmpty())
    assertTrue("the profile itself was replaced", store.saved.getValue(house).facts.isEmpty())
    store.runtime.flush()
    assertTrue(store.usage.buckets.isEmpty() && store.feedback.events.isEmpty())
  }

  @Test fun countsForgottenWhileUnreadableGoByThemselvesOnceTheyCanBeRead() {
    savedBefore()
    store.runtime.forgetScope(house)
    store.runTimers()
    store.unreadable = false
    store.runTimers() // nobody asked for the counts in between
    assertTrue(store.usage.buckets.isEmpty() && store.feedback.events.isEmpty())
    store.runTimers()
    assertTrue("and then it stops", store.scheduled.isEmpty())
  }

  @Test fun countsAnotherPortalForgotAreWrittenAgainAfterAFailure() {
    savedBefore()
    store.unreadable = false
    store.failCounts = true
    store.runtime.mergeIn(MemoryLearner.forgotAll(house, NOW + 1))
    store.failCounts = false
    store.runTimers()
    assertTrue(store.usage.buckets.isEmpty() && store.feedback.events.isEmpty())
  }

  // --- a Forget all that a restart interrupted ----------------------------------------------------------

  private val alex = MemoryScope.Person("p1")
  private val zone = ZoneId.systemDefault() // the runtime's

  @Test fun countsForgottenWhileUnreadableStayForgottenAfterARestart() {
    store.usage = UsageCounts().record(house, "jarvis", NOW, zone).record(alex, "jarvis", NOW, zone)
    store.feedback = ForYouFeedback().with(house, "app:a", ForYouFeedback.Kind.NEVER, NOW)
    store.unreadable = true
    store.runtime.forgetScope(house)
    store.restart()
    store.unreadable = false
    assertEquals(listOf(alex.token), store.runtime.usage().buckets.map { it.scope })
    assertTrue(store.runtime.feedback().events.isEmpty())
    assertEquals("one write for both", 1, store.scheduled.size)
    store.runTimers()
    assertEquals(listOf(alex.token), store.usage.buckets.map { it.scope })
    assertTrue(store.feedback.events.isEmpty())
  }

  private fun savedFacts() = store.saved.getValue(house).facts.map { it.id }

  @Test fun aForgetAllThatCouldNotBeSealedIsDoneAfterARestart() {
    savedBefore()
    store.keyAway(true)
    assertEquals(false, store.runtime.forgetScope(house))
    assertEquals("nothing could be written", listOf(amd.factId), savedFacts())
    store.restart()
    assertTrue(store.runtime.profile(house).facts.isEmpty())
    store.keyAway(false)
    assertTrue(store.runtime.profile(house).facts.isEmpty())
    store.runTimers()
    assertEquals(MemoryProfile(house, pausedMs = NOW, forgotAllMs = NOW), store.saved[house])
    assertTrue(store.usage.buckets.isEmpty() && store.feedback.events.isEmpty())
    assertTrue("and then it stops", store.removals.isEmpty && store.scheduled.isEmpty())
  }

  @Test fun aFactForgottenWhileNothingCouldBeWrittenStaysForgottenAfterARestart() {
    savedBefore()
    store.unreadable = false
    store.runtime.profile(house)
    store.keyAway(true)
    store.runtime.update(house, immediate = true) { MemoryLearner.forget(it, setOf(amd.factId), NOW) }
    store.restart()
    store.runtime.update(house) { MemoryLearner.setPaused(it, true, NOW) } // still away
    store.runTimers()
    store.keyAway(false)
    store.runTimers()
    assertEquals(MemoryFact.State.SUPPRESSED, store.saved.getValue(house).facts.single().state)
    assertTrue(store.saved.getValue(house).paused && store.removals.isEmpty)
  }

  @Test fun aForgetTakenBackIsNotDoneAfterARestart() {
    savedBefore()
    store.unreadable = false
    val before = checkNotNull(store.runtime.snapshot(house))
    store.keyAway(true)
    store.runtime.update(house, immediate = true) { MemoryLearner.forget(it, setOf(amd.factId), NOW) }
    store.runtime.update(house, immediate = true) { before }
    store.runtime.forgetScope(house)
    store.runtime.update(house, immediate = true) { before }
    store.restart()
    store.keyAway(false)
    assertEquals(before.facts.map { it.state }, store.runtime.profile(house).facts.map { it.state })
  }

  @Test fun aProfileThatCanNeverBeReadDoesNotHoldUpTheCountsOfOthers() {
    store.saved[alex] = MemoryProfile(alex)
    store.usage = UsageCounts().record(house, "jarvis", NOW, zone).record(alex, "jarvis", NOW, zone)
    store.broken = alex
    assertTrue(store.runtime.profile(alex).facts.isEmpty())
    assertEquals(2, store.runtime.usage().buckets.size)
    assertTrue(store.runtime.forgetScope(house))
    assertEquals(listOf(alex.token), store.usage.buckets.map { it.scope })
  }

  @Test fun aForgetInTheFutureDoesNotDropNewerUseAtEveryStart() {
    store.saved[house] = MemoryLearner.forgotAll(house, NOW + 100 * MemoryFixtures.DAY)
    store.usage = UsageCounts().record(house, "jarvis", NOW, zone)
    store.feedback = ForYouFeedback().with(house, "app:a", ForYouFeedback.Kind.NEVER, NOW)
    store.restart()
    assertEquals(1, store.runtime.usage().buckets.size)
    assertEquals(1, store.runtime.feedback().events.size)
  }

  @Test fun useRightAfterTheForgetSurvivesARestart() {
    store.usage = UsageCounts().record(house, "jarvis", NOW, zone)
    assertTrue(store.runtime.forgetScope(house))
    store.runtime.recordUsage { it.record(house, "music", NOW, zone) }
    store.runTimers()
    store.restart()
    assertEquals(listOf("music"), store.runtime.usage().buckets.map { it.surface })
  }

  @Test fun forgettingEverythingIsTriedAgainAndHoldsUpNothingNew() {
    remember()
    store.saved[alex] = MemoryLearner.confirm(MemoryProfile(alex), amd, Evidence.Source.EXPLICIT, null, "Kitchen", NOW)
    store.runtime.recordUsage { it.record(house, "jarvis", NOW, zone) }
    store.runTimers()
    store.failWipe = true
    assertEquals(false, store.runtime.forgetAll())
    assertTrue(store.runtime.profile(house).facts.isEmpty())
    store.runtime.update(house) { MemoryLearner.forget(it, setOf(gsw), NOW) }
    store.runTimers()
    assertEquals("written although a file stays", listOf(gsw), savedFacts())
    store.restart()
    assertEquals(listOf(gsw), store.runtime.profile(house).facts.map { it.id })
    assertTrue("nothing old", store.runtime.profile(alex).facts.isEmpty())
    assertTrue(store.runtime.usage().buckets.isEmpty())
    store.failWipe = false
    store.runTimers()
    assertEquals("what is new stays", setOf<MemoryScope>(house), store.saved.keys.toSet())
    assertEquals(listOf(gsw), savedFacts())
    assertTrue(store.usage.buckets.isEmpty())
    assertTrue("and then it stops", store.removals.isEmpty && store.scheduled.isEmpty())
  }

  @Test fun nothingIsReadOrWrittenBeforeWhatIsToGoIsKnown() {
    savedBefore()
    store.unreadable = false
    val before = store.saved[house]
    val toGo = MemoryRemovals(profiles = mapOf(house to NOW), usage = setOf(house))
    store.removals = toGo
    store.removalsUnreadable = true
    assertTrue(store.runtime.profile(house).facts.isEmpty())
    assertTrue(store.runtime.usage().buckets.isEmpty())
    store.runtime.update(house, immediate = true) { MemoryLearner.forget(it, setOf(gsw), NOW + 1) }
    assertEquals(before, store.saved[house])
    assertEquals(toGo, store.removals)
    store.removalsUnreadable = false
    store.runTimers()
    assertEquals(listOf(gsw), savedFacts())
    assertTrue(store.usage.buckets.isEmpty() && store.removals.isEmpty)
  }

  @Test fun aListOfWhatIsToGoThatStaysUnreadableIsGivenUp() {
    savedBefore()
    store.unreadable = false
    store.removalsUnreadable = true
    repeat(10) { assertTrue(store.runtime.profile(house).facts.isEmpty()) } // using it doesn't count as trying
    store.runtime.update(house) { MemoryLearner.forget(it, setOf(gsw), NOW) }
    repeat(MemoryRuntime.REMOVALS_TRIES - 1) { store.runTimers() }
    assertEquals(0, store.saves)
    assertTrue(store.logged.isEmpty())
    store.runTimers()
    assertEquals(setOf(amd.factId, gsw), savedFacts().toSet())
    assertEquals(1, store.runtime.usage().buckets.size)
    assertEquals(1, store.logged.size)
    assertTrue("and then it stops", store.scheduled.isEmpty())
  }

  @Test fun aChangeDuringALongFailureIsWrittenWithTheUsualTimer() {
    store.broken = alex
    store.runtime.update(alex) { MemoryLearner.forget(it, setOf(gsw), NOW) }
    repeat(5) { store.runTimers() }
    remember()
    assertEquals(1, store.scheduled.size)
    store.runTimers()
    assertEquals(listOf(amd.factId), savedFacts())
    assertTrue(store.delays.all { it == MemoryRuntime.WRITE_DELAY_MS })
  }

  @Test fun aFlushInBetweenDoesNotQueueASecondTimer() {
    remember()
    store.runtime.flush()
    remember()
    assertEquals(1, store.scheduled.size)
    store.runTimers()
    assertEquals(2, store.saves)
    remember()
    assertEquals("the next change has one again", 1, store.scheduled.size)
  }

  @Test fun theScreenDoesNotWaitWhileForgottenCountsAreRead() {
    savedBefore()
    store.runtime.forgetScope(house)
    var waited = true
    store.whileLoadingCounts = {
      val screen = thread { store.runtime.profile(house) }
      screen.join(2_000)
      waited = screen.isAlive
    }
    store.runTimers()
    assertEquals(false, waited)
  }

  @Test fun aMovedProfileKeepsItsOldFileUntilTheNewOneIsStored() {
    val local = MemoryScope.Person("local1")
    val stable = MemoryScope.Person("stable1")
    store.saved[local] = MemoryLearner.confirm(MemoryProfile(local), amd, Evidence.Source.EXPLICIT, null, "Kitchen", NOW)
    store.failSaves = true
    store.runtime.adopt(local, stable)
    assertTrue(local in store.saved)
    store.failSaves = false
    store.runtime.adopt(local, stable)
    store.runtime.flush()
    assertTrue(stable in store.saved)
  }

  @Test fun everyChangeBumpsTheRevision() {
    val before = store.runtime.revision.value
    remember()
    assertEquals(before + 1, store.runtime.revision.value)
  }
}
