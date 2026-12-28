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

  @Test fun whatWasMadeAfterTheForgetSurvivesARestart() {
    val hour = ForYouFeedback.HOUR_MS
    store.saved[house] = MemoryLearner.forgotAll(house, NOW)
    store.usage = listOf(NOW - hour, NOW, NOW + hour).fold(UsageCounts()) { c, at -> c.record(house, "jarvis", at, zone) }
    store.feedback = ForYouFeedback().with(house, "app:a", ForYouFeedback.Kind.NEVER, NOW)
        .with(house, "app:b", ForYouFeedback.Kind.NEVER, NOW + 1)
    store.clock = NOW + 2 * hour
    val later = UsageCounts().record(house, "jarvis", NOW + hour, zone)
    assertEquals("the hour of the forget goes, the next one stays", later, store.runtime.usage())
    assertEquals(listOf("app:b"), store.runtime.feedback().events.map { it.surface })
  }

  @Test fun countsWaitForTheProfileThatTellsWhatWasForgotten() {
    store.saved[house] = MemoryLearner.forgotAll(house, NOW)
    store.usage = UsageCounts().record(house, "jarvis", NOW, zone)
    val before = store.usage
    store.failingReads = 1
    assertTrue(store.runtime.usage().buckets.isEmpty())
    store.runtime.flush()
    assertEquals("not written over meanwhile", before, store.usage)
    assertTrue(store.runtime.usage().buckets.isEmpty())
    store.runTimers()
    assertTrue(store.usage.buckets.isEmpty())
  }

  @Test fun forgettingEverythingIsTriedAgainAndNothingOldLoadsMeanwhile() {
    remember()
    store.runtime.recordUsage { it.record(house, "jarvis", NOW, zone) }
    store.runTimers()
    val before = store.saved[house]
    store.failWipe = true
    assertEquals(false, store.runtime.forgetAll())
    assertTrue(store.runtime.profile(house).facts.isEmpty())
    store.runtime.update(house) { MemoryLearner.forget(it, setOf(gsw), NOW) }
    store.runTimers()
    assertEquals("nothing new next to the old", before, store.saved[house])
    store.failWipe = false
    store.runTimers()
    assertEquals(listOf(gsw), store.saved.getValue(house).facts.map { it.id })
    assertTrue(store.usage.buckets.isEmpty())
    assertTrue("and then it stops", store.scheduled.isEmpty())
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
