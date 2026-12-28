/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.memory

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The profiles and usage counts in memory, written back debounced (plan §3.2: at most one write per [WRITE_DELAY_MS],
 * Forget at once). Every read and change goes through one lock, and the values it hands out are immutable, so the
 * provider's binder threads and the "What Jarvis knows" screen can share it. Storage, the timer and the clock are
 * seams, so the debounce and Forget rules are JVM-tested. [profilesSaved] runs after a profile reaches disk, so the
 * other Portals hear of it ([MemorySync], slice 5).
 *
 * A load that returns null means "there is a file, but it can't be read now". It is tried again on every use, and
 * nothing is written over the file before that worked: a profile's changes wait in memory and are merged in, and counts
 * and chip feedback made meanwhile are dropped.
 */
internal class MemoryRuntime(
    private val load: (MemoryScope) -> MemoryProfile?,
    private val save: (MemoryProfile) -> Boolean,
    private val loadUsage: () -> UsageCounts?,
    private val saveUsage: (UsageCounts) -> Boolean,
    private val remove: (MemoryScope) -> Boolean,
    private val wipe: () -> Boolean,
    private val schedule: (delayMs: Long, task: () -> Unit) -> Unit,
    private val now: () -> Long,
    private val loadFeedback: () -> ForYouFeedback? = { ForYouFeedback() },
    private val saveFeedback: (ForYouFeedback) -> Boolean = { true },
    private val profilesSaved: () -> Unit = {},
) {
  private val lock = Any()
  /**
   * Held from taking something out of memory until it is on disk, by every write: an older copy still on its way could
   * otherwise land after a Forget all and be back at the next start. Taken before [lock], never inside it.
   */
  private val writing = Any()
  private var profiles: Map<MemoryScope, MemoryProfile> = emptyMap()
  /** Scopes whose file couldn't be read yet; what [profiles] has for them is only what is new. */
  private var unread: Set<MemoryScope> = emptySet()
  /** Scopes forgotten while the counts or the feedback couldn't be read: dropped from them once they are. */
  private var forgotten: Set<MemoryScope> = emptySet()
  private var usage: UsageCounts? = null
  private var dirty: Set<MemoryScope> = emptySet()
  private var usageDirty = false
  private var feedback: ForYouFeedback? = null
  private var feedbackDirty = false
  private var writePending = false
  private val revisions = MutableStateFlow(0)

  /** Bumped after every change, so a screen showing a profile knows to read it again. */
  val revision: StateFlow<Int> = revisions.asStateFlow()

  /** [scope]'s profile with decay applied, loading it on first use. */
  fun profile(scope: MemoryScope): MemoryProfile = synchronized(lock) {
    MemoryLearner.refresh(cached(scope), now())
  }

  /**
   * Whether [scope]'s file could be read, tried again now if not. Until then nothing may be learned: what is in memory
   * doesn't say whether learning is paused.
   */
  fun readable(scope: MemoryScope): Boolean = snapshot(scope) != null

  /** [scope]'s profile for an Undo, or null while its file can't be read: put back, that would replace what is in it. */
  fun snapshot(scope: MemoryScope): MemoryProfile? = synchronized(lock) {
    val known = profile(scope)
    known.takeIf { scope !in unread }
  }

  /** Applies [change] to [scope]'s profile; [immediate] writes now (Forget), otherwise within [WRITE_DELAY_MS]. */
  fun update(scope: MemoryScope, immediate: Boolean = false, change: (MemoryProfile) -> MemoryProfile): MemoryProfile {
    val next = synchronized(lock) {
      val updated = change(cached(scope)).normalized()
      profiles = profiles + (scope to updated)
      dirty = dirty + scope
      updated
    }
    revisions.value++
    if (immediate) flush() else scheduleWrite()
    return next
  }

  /** Counts one open of [surface] for [scope]; written with the next debounced write. */
  fun recordUsage(change: (UsageCounts) -> UsageCounts) {
    synchronized(lock) {
      usage = change(knownUsage() ?: return)
      usageDirty = true
    }
    scheduleWrite()
  }

  /** The usage counts within their retention window (pruned on read, so a long quiet spell leaves nothing stale). */
  fun usage(): UsageCounts = synchronized(lock) {
    knownUsage()?.pruned(now(), java.time.ZoneId.systemDefault())?.also { usage = it } ?: UsageCounts()
  }

  /** What was done with the "For you right now" chips, within its retention (pruned on read). */
  fun feedback(): ForYouFeedback = synchronized(lock) {
    knownFeedback()?.pruned(now())?.also { feedback = it } ?: ForYouFeedback()
  }

  /** Applies [change] to the chip feedback; written with the next debounced write, or now when [immediate]. */
  fun recordFeedback(immediate: Boolean = false, change: (ForYouFeedback) -> ForYouFeedback) {
    synchronized(lock) {
      feedback = change(knownFeedback() ?: return)
      feedbackDirty = true
    }
    revisions.value++
    if (immediate) flush() else scheduleWrite()
  }

  /** Writes everything changed since the last write. */
  fun flush() {
    if (synchronized(writing) { writeChanged() }) profilesSaved()
  }

  /** Under [writing], so what it takes from memory is still the newest when it lands. True when a profile was stored. */
  private fun writeChanged(): Boolean {
    var waiting = false
    val (toSave, counts, chips) = synchronized(lock) {
      writePending = false
      dirty.forEach { cached(it) } // reads those still unread, and merges
      if (forgotten.isNotEmpty() && knownUsage() != null && knownFeedback() != null) forgotten = emptySet()
      val ready = dirty - unread
      val out = Triple(ready.mapNotNull { profiles[it] }, usage?.takeIf { usageDirty }, feedback?.takeIf { feedbackDirty })
      dirty = dirty - ready
      waiting = dirty.isNotEmpty() || forgotten.isNotEmpty()
      usageDirty = false
      feedbackDirty = false
      out
    }
    if (waiting) scheduleWrite() // until the files can be read
    val failed = toSave.filterNot(save).map { it.scope }.toSet()
    val usageFailed = counts != null && !saveUsage(counts)
    val feedbackFailed = chips != null && !saveFeedback(chips)
    if (failed.isNotEmpty() || usageFailed || feedbackFailed) {
      synchronized(lock) {
        dirty = dirty + failed
        usageDirty = usageDirty || usageFailed
        feedbackDirty = feedbackDirty || feedbackFailed
      }
      // Not only with the next change: on the main thread a write doesn't wait for the Keystore.
      scheduleWrite()
    }
    return toSave.size > failed.size
  }

  /**
   * "Forget all" on the screen: everything about [scope] (its profile, Recent topics, usage counts and what was done
   * with its suggestions), at once. Its pause setting goes with it. What stays is only the tombstone
   * ([MemoryLearner.forgotAll]), so every other Portal forgets the same when it syncs. True when it is all written.
   */
  fun forgetScope(scope: MemoryScope): Boolean {
    val (saved, countsSaved) = synchronized(writing) { writeForgotten(scope) }
    revisions.value++
    if (saved) profilesSaved()
    return saved && countsSaved
  }

  /** Under [writing]. Whether the tombstone, and whether the counts and the feedback without [scope], were stored. */
  private fun writeForgotten(scope: MemoryScope): Pair<Boolean, Boolean> {
    val tombstone = MemoryLearner.forgotAll(scope, now())
    val (counts, chips) = synchronized(lock) {
      profiles = profiles + (scope to tombstone)
      unread = unread - scope // whatever the file has is to go
      dirty = dirty - scope
      wipeCounts(scope)
    }
    val saved = save(tombstone)
    if (!saved) {
      synchronized(lock) { dirty = dirty + scope }
      scheduleWrite()
    }
    return saved to storeWiped(counts, chips)
  }

  /** Under [writing]: stores what [wipeCounts] left. What fails, or couldn't be read, follows with a later write. */
  private fun storeWiped(counts: UsageCounts?, chips: ForYouFeedback?): Boolean {
    val chipsSaved = chips != null && saveFeedback(chips)
    val usageSaved = counts != null && saveUsage(counts)
    if (chipsSaved && usageSaved) return true
    synchronized(lock) {
      usageDirty = usageDirty || (counts != null && !usageSaved)
      feedbackDirty = feedbackDirty || (chips != null && !chipsSaved)
    }
    scheduleWrite()
    return false
  }

  /**
   * Another Portal's copy of [theirs]'s scope, merged in ([MemorySync.merge]) and written at once. A newer "Forget
   * all" in it drops this Portal's usage counts and chip feedback for the scope too. Returns the merged profile.
   */
  fun mergeIn(theirs: MemoryProfile): MemoryProfile {
    val (merged, changed) = synchronized(writing) { takeIn(theirs) }
    if (changed) {
      revisions.value++
      flush()
    }
    return merged
  }

  /** Under [writing]: [theirs] merged in memory, whether that changed anything, and what it wiped gone from disk. */
  private fun takeIn(theirs: MemoryProfile): Pair<MemoryProfile, Boolean> {
    val scope = theirs.scope
    val (merged, changed, wiped) = synchronized(lock) {
      val mine = MemoryLearner.refresh(cached(scope), now())
      val merged = MemorySync.merge(mine, theirs, now())
      val changed = merged != mine
      if (changed) {
        profiles = profiles + (scope to merged)
        dirty = dirty + scope
      }
      // Against an unread profile anything looks new; [cached] compares once it is read.
      val wiped = scope !in unread && MemorySync.wipedBy(mine, merged)
      Triple(merged, changed, if (wiped) wipeCounts(scope) else null)
    }
    if (wiped != null) storeWiped(wiped.first, wiped.second)
    return merged to changed
  }

  /**
   * Moves [from]'s profile into [to] (merged with anything already there) and removes [from]: profiles kept under a
   * Portal-local person id before slice 5 move to the household-stable one. Nothing happens if [from] has nothing.
   */
  fun adopt(from: MemoryScope, to: MemoryScope) {
    if (from == to) return
    val old = synchronized(lock) { cached(from) }
    if (old.facts.isEmpty() && old.recentTopics.isEmpty() && !old.paused) {
      synchronized(lock) { profiles = profiles - from }
      return
    }
    mergeIn(old.copy(scope = to).normalized())
    val stored = synchronized(lock) {
      profiles = profiles - from
      dirty = dirty - from
      to !in dirty
    }
    if (stored) remove(from) // else the next start moves it again
  }

  /**
   * [scope]'s usage counts and chip feedback dropped in memory (under [lock]); the caller writes them. Null for what
   * can't be read now: [scope] then goes once it can.
   */
  private fun wipeCounts(scope: MemoryScope): Pair<UsageCounts?, ForYouFeedback?> {
    val counts = knownUsage()?.without(scope)?.also { usage = it; usageDirty = false }
    val chips = knownFeedback()?.without(scope)?.also { feedback = it; feedbackDirty = false }
    if (counts == null || chips == null) forgotten = forgotten + scope
    return counts to chips
  }

  private fun knownUsage(): UsageCounts? = usage ?: loadUsage()?.let { stored ->
    usageDirty = forgotten.isNotEmpty()
    forgotten.fold(stored) { counts, scope -> counts.without(scope) }.also { usage = it }
  }

  private fun knownFeedback(): ForYouFeedback? = feedback ?: loadFeedback()?.let { stored ->
    feedbackDirty = forgotten.isNotEmpty()
    forgotten.fold(stored) { chips, scope -> chips.without(scope) }.also { feedback = it }
  }

  /** Forget all: every profile and every count, in memory and on disk, at once. True when nothing remains. */
  fun forgetAll(): Boolean {
    val gone = synchronized(writing) { wipeAll() }
    revisions.value++
    return gone
  }

  private fun wipeAll(): Boolean {
    synchronized(lock) {
      profiles = emptyMap()
      unread = emptySet()
      usage = UsageCounts()
      feedback = ForYouFeedback()
      dirty = emptySet()
      usageDirty = false
      feedbackDirty = false
    }
    return wipe()
  }

  /** [scope]'s profile in memory, read on first use and again while that fails (under [lock]). */
  private fun cached(scope: MemoryScope): MemoryProfile {
    val known = profiles[scope]
    if (known != null && scope !in unread) return known
    val stored = load(scope)
    if (stored == null) {
      unread = unread + scope
      return known ?: MemoryProfile(scope)
    }
    if (scope in unread) revisions.value++ // a screen may be showing less
    unread = unread - scope
    val all = if (known == null) stored else MemorySync.merge(stored, known, now())
    profiles = profiles + (scope to all)
    if (known != null && MemorySync.wipedBy(stored, all)) {
      wipeCounts(scope)
      usageDirty = usage != null
      feedbackDirty = feedback != null
    }
    return all
  }

  private fun scheduleWrite() {
    val first = synchronized(lock) { (!writePending).also { writePending = true } }
    if (first) schedule(WRITE_DELAY_MS) { flush() }
  }

  companion object {
    const val WRITE_DELAY_MS = 30_000L
  }
}
