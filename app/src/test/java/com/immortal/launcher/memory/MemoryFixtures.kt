/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.memory

import java.io.File

/** Shared test inputs: the bundled dictionary (read from the source tree) and a few clocks. */
internal object MemoryFixtures {
  val dictionary: MemoryDictionary by lazy {
    MemoryDictionary.parse(File("src/main/assets/memory/dictionary.json").readText())
  }

  const val DAY = MemoryFact.DAY_MS

  /** 2026-11-23 15:00 UTC, a Monday. */
  const val NOW = 1_795_446_000_000L

  fun digest(id: String, vararg user: String, tools: List<MemoryDigest.ToolCall> = emptyList()) =
      MemoryDigest(id, NOW, null, user.toList(), tools)

  fun observe(id: String, vararg user: String, known: Set<String> = emptySet()) =
      MemoryExtractor(dictionary).extract(digest(id, *user), known)

  /** A runtime over in-memory maps, with the write timer captured instead of run. */
  class FakeStore {
    val saved = mutableMapOf<MemoryScope, MemoryProfile>()
    var usage = UsageCounts()
    var feedback = ForYouFeedback()
    var saves = 0
    var failSaves = false
    /** Writing the counts and the chip feedback fails. */
    var failCounts = false
    /** Forget all can't delete the files. */
    var failWipe = false
    val scheduled = mutableListOf<() -> Unit>()
    var clock = NOW
    var signals = 0
    /** The files are there but can't be read. */
    var unreadable = false
    /** Runs once, while a profile is on its way to the disk. */
    var whileSaving: (() -> Unit)? = null
    /** How many of the next profile reads fail. */
    var failingReads = 0
    /** This one's profile can never be read. */
    var broken: MemoryScope? = null
    var removals = MemoryRemovals()
    var removalsUnreadable = false
    /** The delays asked for, in order. */
    val delays = mutableListOf<Long>()
    val logged = mutableListOf<String>()
    /** Runs once, while the counts are being read. */
    var whileLoadingCounts: (() -> Unit)? = null

    var runtime = newRuntime()
      private set

    /** The Keystore is away (or back): nothing sealed can be read or written. */
    fun keyAway(away: Boolean) {
      unreadable = away
      failSaves = away
      failCounts = away
    }

    /** A new process over the same files; what was only in memory is gone, and so are the timers. */
    fun restart() {
      scheduled.clear()
      runtime = newRuntime()
    }

    private fun newRuntime() = MemoryRuntime(
        load = { if (unreadable || it == broken || failingReads-- > 0) null else saved[it] ?: MemoryProfile(it) },
        save = { p -> saves++; whileSaving?.also { whileSaving = null }?.invoke(); if (failSaves) false else { saved[p.scope] = p; true } },
        loadUsage = { whileLoadingCounts?.also { whileLoadingCounts = null }?.invoke(); usage.takeUnless { unreadable } },
        saveUsage = { if (!failCounts) usage = it; !failCounts },
        remove = { saved.remove(it); true },
        wipe = { keep ->
          if (!failWipe) {
            saved.keys.filter { it.token !in keep }.forEach { saved.remove(it) }
            if (MemoryRemovals.USAGE !in keep) usage = UsageCounts()
            if (MemoryRemovals.FEEDBACK !in keep) feedback = ForYouFeedback()
          }
          !failWipe
        },
        schedule = { ms, task -> delays += ms; scheduled += task },
        now = { clock },
        loadFeedback = { feedback.takeUnless { unreadable } },
        saveFeedback = { if (!failCounts) feedback = it; !failCounts },
        profilesSaved = { signals++ },
        loadRemovals = { removals.takeUnless { removalsUnreadable } },
        saveRemovals = { removals = it; true },
        log = { logged += it },
    )

    fun runTimers() {
      val tasks = scheduled.toList()
      scheduled.clear()
      tasks.forEach { it() }
    }
  }
}
