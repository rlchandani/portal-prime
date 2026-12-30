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
 *
 * What was forgotten but isn't out of its file yet is noted in [MemoryRemovals], on disk too ([saveRemovals]), and is
 * applied to each file as that is read. Until those notes themselves could be read, every file counts as unread; after
 * [REMOVALS_TRIES] timed tries they count as damaged, which is as if there were none.
 */
internal class MemoryRuntime(
    private val load: (MemoryScope) -> MemoryProfile?,
    private val save: (MemoryProfile) -> Boolean,
    private val loadUsage: () -> UsageCounts?,
    private val saveUsage: (UsageCounts) -> Boolean,
    private val remove: (MemoryScope) -> Boolean,
    /** Deletes every file but those named, and tells whether that worked. */
    private val wipe: (keep: Set<String>) -> Boolean,
    private val schedule: (delayMs: Long, task: () -> Unit) -> Unit,
    private val now: () -> Long,
    private val loadFeedback: () -> ForYouFeedback? = { ForYouFeedback() },
    private val saveFeedback: (ForYouFeedback) -> Boolean = { true },
    private val profilesSaved: () -> Unit = {},
    private val loadRemovals: () -> MemoryRemovals? = { MemoryRemovals() },
    private val saveRemovals: (MemoryRemovals) -> Boolean = { true },
    private val log: (String) -> Unit = {},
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
  /** What is still to go from the files. On disk are [removalsOnDisk]; null while that isn't known. */
  private var removals = MemoryRemovals()
  private var removalsOnDisk: MemoryRemovals? = null
  /** [removals] has what was on disk. */
  private var removalsRead = false
  /** How often a queued write tried to read them. */
  private var removalsTries = 0
  private var usage: UsageCounts? = null
  private var dirty: Set<MemoryScope> = emptySet()
  private var usageDirty = false
  private var feedback: ForYouFeedback? = null
  private var feedbackDirty = false
  /** A write is queued with [schedule]. Only that write clears it, so there is never a second one. */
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
      val before = cached(scope)
      val updated = change(before).normalized()
      removals = removals.changed(scope, before, updated)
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
    if (!synchronized(lock) { removalsKnown() }) {
      scheduleWrite()
      return false
    }
    finishWipe()
    readForgotten()
    val (toSave, counts, chips) = synchronized(lock) {
      (dirty + removals.inProfiles).forEach { cached(it) } // reads those still unread, and merges
      val ready = dirty - unread
      val out = Triple(ready.mapNotNull { profiles[it] }, usage?.takeIf { usageDirty }, feedback?.takeIf { feedbackDirty })
      dirty = dirty - ready
      usageDirty = false
      feedbackDirty = false
      out
    }
    val (saved, failed) = toSave.partition { save(it) }
    val usageSaved = counts != null && saveUsage(counts)
    val feedbackSaved = chips != null && saveFeedback(chips)
    val left = synchronized(lock) {
      // Something changed meanwhile may be to go as well: then the next write tells.
      saved.forEach { if (it.scope !in dirty) removals = removals.profileStored(it.scope) }
      if (usageSaved && !usageDirty) removals = removals.usageStored()
      if (feedbackSaved && !feedbackDirty) removals = removals.feedbackStored()
      dirty = dirty + failed.map { it.scope }
      usageDirty = usageDirty || (counts != null && !usageSaved)
      feedbackDirty = feedbackDirty || (chips != null && !feedbackSaved)
      dirty.isNotEmpty() || usageDirty || feedbackDirty || !removals.isEmpty
    }
    // Not only with the next change: on the main thread a write doesn't wait for the Keystore.
    if (!keepRemovals() || left) scheduleWrite()
    return saved.isNotEmpty()
  }

  /** Under [writing]: puts [removals] on disk if something else is there. False when that failed. */
  private fun keepRemovals(): Boolean {
    val current = synchronized(lock) { removals.takeIf { it != removalsOnDisk } } ?: return true
    if (!saveRemovals(current)) return false
    synchronized(lock) { removalsOnDisk = current }
    return true
  }

  /** Whether [removals] is complete, read now if not (under [lock]). */
  private fun removalsKnown(): Boolean {
    if (removalsRead) return true
    val stored = loadRemovals()
    if (stored == null && removalsTries < REMOVALS_TRIES) {
      scheduleWrite()
      return false
    }
    if (stored == null) log("memory removals: still can't be read; starting empty")
    removalsRead = true
    removalsOnDisk = stored
    if (stored != null && !stored.isEmpty) {
      removals = stored + removals
      scheduleWrite()
    }
    if (unread.isNotEmpty()) revisions.value++ // they can be read now
    return true
  }

  /**
   * "Forget all" on the screen: everything about [scope] (its profile, Recent topics, usage counts and what was done
   * with its suggestions), at once. Its pause setting goes with it. What stays is only the tombstone
   * ([MemoryLearner.forgotAll]), so every other Portal forgets the same when it syncs. True when it is all written.
   */
  fun forgetScope(scope: MemoryScope): Boolean {
    val saved = synchronized(writing) {
      synchronized(lock) { drop(scope) }
      writeChanged()
    }
    revisions.value++
    if (saved) profilesSaved()
    return synchronized(lock) { !removals.concerns(scope) }
  }

  /** [forgetScope] for the main thread: gone from memory at once, but on disk only after the [flush] that must follow. */
  fun forgetScopeInMemory(scope: MemoryScope) {
    synchronized(lock) { drop(scope) }
    revisions.value++
    scheduleWrite()
  }

  /** Under [lock]. */
  private fun drop(scope: MemoryScope) {
    val atMs = now()
    profiles = profiles + (scope to MemoryLearner.forgotAll(scope, atMs))
    unread = unread - scope // whatever the file has is to go
    dirty = dirty + scope
    removals = removals.withProfile(scope, atMs)
    wipeCounts(scope)
  }

  /**
   * Another Portal's copy of [theirs]'s scope, merged in ([MemorySync.merge]) and written at once. A newer "Forget
   * all" in it drops this Portal's usage counts and chip feedback for the scope too. Returns the merged profile.
   */
  fun mergeIn(theirs: MemoryProfile): MemoryProfile {
    val scope = theirs.scope
    val (merged, changed) = synchronized(lock) {
      val mine = MemoryLearner.refresh(cached(scope), now())
      val both = MemorySync.merge(mine, theirs, now())
      if (both != mine) {
        profiles = profiles + (scope to both)
        dirty = dirty + scope
      }
      // Against an unread profile anything looks new; [cached] compares once it is read.
      if (scope !in unread && MemorySync.wipedBy(mine, both)) wipeCounts(scope)
      both to (both != mine)
    }
    if (changed) {
      revisions.value++
      flush()
    }
    return merged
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
      (to !in dirty).also { moved -> if (moved) removals = removals.profileStored(from) }
    }
    if (stored) remove(from) // else the next start moves it again
  }

  /** Drops [scope]'s usage counts and chip feedback, now or once they can be read (under [lock]); a write follows. */
  private fun wipeCounts(scope: MemoryScope) {
    removals = removals.copy(usage = removals.usage + scope, feedback = removals.feedback + scope)
    knownUsage()?.let { usage = it.without(scope); usageDirty = true }
    knownFeedback()?.let { feedback = it.without(scope); feedbackDirty = true }
  }

  private fun knownUsage(): UsageCounts? {
    usage?.let { return it }
    return if (removalsKnown()) storedUsage()?.let { takeUsage(it) } else null
  }

  private fun knownFeedback(): ForYouFeedback? {
    feedback?.let { return it }
    return if (removalsKnown()) storedFeedback()?.let { takeFeedback(it) } else null
  }

  private fun storedUsage(): UsageCounts? =
      if (synchronized(lock) { removals.awaitsWipe(MemoryRemovals.USAGE) }) UsageCounts() else loadUsage()

  private fun storedFeedback(): ForYouFeedback? =
      if (synchronized(lock) { removals.awaitsWipe(MemoryRemovals.FEEDBACK) }) ForYouFeedback() else loadFeedback()

  /** [stored] without what is to go, now in memory (under [lock]). */
  private fun takeUsage(stored: UsageCounts): UsageCounts {
    val left = removals.usage.fold(stored) { counts, scope -> counts.without(scope) }
    usage = left
    usageDirty = removals.usage.isNotEmpty()
    return left
  }

  /** As [takeUsage]. */
  private fun takeFeedback(stored: ForYouFeedback): ForYouFeedback {
    val left = removals.feedback.fold(stored) { chips, scope -> chips.without(scope) }
    feedback = left
    feedbackDirty = removals.feedback.isNotEmpty()
    return left
  }

  /**
   * Under [writing], so the files stay as they are: reads the counts and the feedback something is still to go from.
   * Outside [lock], which the screen waits for: a Keystore that is away can take a while.
   */
  private fun readForgotten() {
    val (needUsage, needFeedback) = synchronized(lock) {
      Pair(usage == null && removals.usage.isNotEmpty(), feedback == null && removals.feedback.isNotEmpty())
    }
    val counts = if (needUsage) storedUsage() else null
    val chips = if (needFeedback) storedFeedback() else null
    synchronized(lock) {
      if (counts != null && usage == null) takeUsage(counts)
      if (chips != null && feedback == null) takeFeedback(chips)
    }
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
      removals = MemoryRemovals(wiped = emptySet())
      removalsRead = true // whatever else was to go is in this
    }
    writeChanged()
    return synchronized(lock) { removals.wiped == null }
  }

  /** Under [writing]: deletes what a Forget all is still to delete. What stays is not read, but may be written over. */
  private fun finishWipe() {
    val keep = synchronized(lock) { removals.wiped } ?: return
    if (wipe(keep)) synchronized(lock) { removals = removals.copy(wiped = null) }
  }

  /** [scope]'s profile in memory, read on first use and again while that fails (under [lock]). */
  private fun cached(scope: MemoryScope): MemoryProfile {
    val known = profiles[scope]
    if (known != null && scope !in unread) return known
    val read = when {
      !removalsKnown() -> null
      removals.awaitsWipe(scope.token) -> MemoryProfile(scope)
      else -> load(scope)
    }
    if (read == null) {
      unread = unread + scope
      return known ?: MemoryProfile(scope)
    }
    if (scope in unread) revisions.value++ // a screen may be showing less
    unread = unread - scope
    val stored = removals.applied(read)
    if (scope in removals.inProfiles) dirty = dirty + scope
    val all = if (known == null) stored else MemorySync.merge(stored, known, now())
    profiles = profiles + (scope to all)
    if (known != null && MemorySync.wipedBy(stored, all)) wipeCounts(scope)
    return all
  }

  private fun scheduleWrite() {
    val first = synchronized(lock) { (!writePending).also { writePending = true } }
    if (first) schedule(WRITE_DELAY_MS) {
      synchronized(lock) {
        writePending = false // first, so a change made during the write queues the next one
        if (!removalsRead) removalsTries++
      }
      flush()
    }
  }

  companion object {
    const val WRITE_DELAY_MS = 30_000L
    const val REMOVALS_TRIES = 5
  }
}
