/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One line per process start: how long until Home's app list (and so the favourites row) was available,
 * and how much of that was [loadApps]. Times and a count only, never an app's name.
 */
internal class HomeAppsStartupLog(
    private val sinceProcessStart: () -> Long,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
) {
  private val logged = AtomicBoolean(false)
  @Volatile private var loadMs = 0L

  fun <T> timeLoad(load: () -> List<T>): List<T> {
    val started = clock()
    return load().also { loadMs = clock() - started }
  }

  /** The list of [count] apps can be read by Home from now on. */
  fun published(count: Int) {
    if (!logged.compareAndSet(false, true)) return
    // A diagnostic must never cost Home its apps.
    runCatching { log("apps-ready sinceProcessStartMs=${sinceProcessStart()} loadAppsMs=$loadMs apps=$count") }
  }

  companion object {
    private const val TAG = "HomeApps"

    val shared = HomeAppsStartupLog(
        sinceProcessStart = { SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() },
        clock = { SystemClock.elapsedRealtime() },
        log = { Log.i(TAG, it) },
    )
  }
}
