/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log

/**
 * Loads a saved household file at startup on its own thread, then starts what depends on it.
 *
 * `after` runs on that thread, after the load, even when the load failed: the stores load on first use anyway, and a
 * reminder must never depend on this thread's luck. A route, a card or Jarvis asking earlier loads for itself: the
 * stores load once, under their lock. Where no thread can be started, both run at once on the caller's.
 */
internal class StartupLoad(
    private val spawn: (String, () -> Unit) -> Unit = ::startThread,
    private val nowNs: () -> Long = System::nanoTime,
    private val log: (String) -> Unit = { Log.i(StartupTimes.TAG, it) },
) {
  fun run(name: String, load: () -> Unit, after: () -> Unit) {
    val asked = nowNs()
    val work = {
      val from = nowNs()
      // Type only: these files hold what people wrote.
      runCatching { load() }.onFailure { log("startup_load name=$name failed=${it.javaClass.simpleName}") }
      val end = nowNs()
      log("startup_load name=$name load_us=${(end - from) / 1_000L} since_asked_us=${(end - asked) / 1_000L}")
      after()
    }
    runCatching { spawn(name, work) }.onFailure {
      log("startup_load name=$name thread=none reason=${it.javaClass.simpleName}")
      work()
    }
  }
}

private fun startThread(name: String, work: () -> Unit) {
  Thread(work, "hearthpane-load-$name").apply { isDaemon = true }.start()
}
