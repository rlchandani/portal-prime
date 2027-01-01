/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Clears what is only kept for a while, at each start and then once a day, on its own background thread. */
internal object LeftoverCleanup {
  private const val TAG = "LeftoverCleanup"
  private var scheduler: ScheduledExecutorService? = null // guarded by this

  /** Once per process; safe to call again. */
  @Synchronized fun start(context: Context) {
    if (scheduler != null) return
    val app = context.applicationContext
    scheduler = Executors.newSingleThreadScheduledExecutor { task ->
      Thread(task, "leftover-cleanup").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }.also {
      it.scheduleWithFixedDelay({ runCatching { run(app) }.onFailure { e -> Log.w(TAG, "cleanup failed", e) } },
          0L, 1L, TimeUnit.DAYS)
    }
  }

  internal fun run(context: Context) {
    runCatching { BrokenDownloads.clear(context) }.onFailure { Log.w(TAG, "broken downloads not cleared", it) }
    NetworkPhotoCopy.clearLeftover(homePhotoCopy(context))
    SavedRows.dropOld(context)
    SavedFiles.dropOld(context.filesDir)
    CalendarFeedKeep.tidy()
    FaceFocusStore.tidy(context.filesDir)
  }
}
