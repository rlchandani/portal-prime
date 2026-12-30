/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.Handler
import android.util.Log

/**
 * How long Home's setup after the first frame keeps the main thread. Durations and step names only.
 *
 * Always, once per process, tag [TAG]: `startup_steps` (every deferred step) and `startup_alerts` (when reminders were
 * first checked, since the process started). At boot `boot_again`: the four alarm setups [BootReceiver] repeats.
 * After `adb shell setprop log.tag.StartupTimes DEBUG` also
 * `main_blocks`: the longest single main-thread message in the [MainBlockProbe.WINDOW_MS] after setup began.
 */
internal object StartupTimes {
  const val TAG = "StartupTimes"
}

/** Times each deferred step. Main thread only. */
internal class StartupStepTimes(private val nowNs: () -> Long) {
  private var took: List<Pair<String, Long>> = emptyList()

  /** Runs [action]; one that throws is not counted, and its exception goes on. */
  fun time(name: String, action: () -> Unit) {
    val from = nowNs()
    action()
    took = took + (name to (nowNs() - from) / NS_PER_US)
  }

  fun line(): String {
    val longest = took.maxByOrNull { it.second }
    val watched = WATCHED.map { name -> name to took.filter { it.first == name }.sumOf { it.second } }
    return "steps=${took.size} all_us=${took.sumOf { it.second }} longest=${longest?.first ?: "-"} " +
        "longest_us=${longest?.second ?: 0L} three_us=${watched.sumOf { it.second }} " +
        watched.joinToString(" ") { (name, us) -> "${name}_us=$us" } +
        " ${CHIMES}_us=${took.filter { it.first == CHIMES }.sumOf { it.second }}"
  }

  companion object {
    private const val NS_PER_US = 1_000L
    /** The steps that read a saved household file. */
    val WATCHED = listOf("HouseholdList", "Chores", "Reminders")
    /** Ran before the first frame until it became a step: what it takes here is what that frame no longer waits for. */
    const val CHIMES = "Chimes"
  }
}

/** The longest main-thread message, from the two lines a Looper prints around each one. Main thread only. */
internal class MainBlocks(private val nowNs: () -> Long) {
  private var startedNs: Long? = null
  private var messages = 0
  private var longestUs = 0L
  private var over16 = 0
  private var over50 = 0

  fun onPrinted(line: String) {
    if (line.startsWith(">>>>>")) {
      startedNs = nowNs()
      return
    }
    val from = startedNs ?: return
    startedNs = null
    val us = (nowNs() - from) / 1_000L
    messages++
    longestUs = maxOf(longestUs, us)
    if (us > 16_000L) over16++
    if (us > 50_000L) over50++
  }

  fun line(): String = "messages=$messages longest_us=$longestUs over_16ms=$over16 over_50ms=$over50"
}

/** Watches the main thread for a short while, only when asked for by the log property (it makes every message slower). */
internal object MainBlockProbe {
  const val WINDOW_MS = 5_000L

  fun startIfAsked(main: Handler) {
    if (!Log.isLoggable(StartupTimes.TAG, Log.DEBUG)) return
    val blocks = MainBlocks(System::nanoTime)
    main.looper.setMessageLogging { line -> blocks.onPrinted(line) }
    main.postDelayed({
      main.looper.setMessageLogging(null)
      Log.i(StartupTimes.TAG, "main_blocks window_ms=$WINDOW_MS ${blocks.line()}")
    }, WINDOW_MS)
  }
}
