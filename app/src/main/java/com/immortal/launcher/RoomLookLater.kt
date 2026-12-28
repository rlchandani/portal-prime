/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit

/**
 * Where [RoomLookSender]'s later posts run: they block on the network, so not on a shared timer. The one thread starts
 * with the first task and ends when nothing is left to do.
 */
internal class RoomLookLater(private val warn: (String) -> Unit = { Log.w("HearthpaneRoomLook", it) }) {
  private val worker = ScheduledThreadPoolExecutor(1, ThreadFactory { task -> Thread(task, THREAD).apply { isDaemon = true } }).apply {
    setKeepAliveTime(IDLE_S, TimeUnit.SECONDS)
    allowCoreThreadTimeOut(true)
  }

  fun run(delayMs: Long, task: () -> Unit) {
    val guarded = Runnable { runCatching(task).onFailure { warn("room picture task failed: ${it.javaClass.simpleName}") } }
    worker.schedule(guarded, delayMs, TimeUnit.MILLISECONDS)
  }

  companion object {
    const val THREAD = "hearthpane-room-look-later"
    private const val IDLE_S = 5L
  }
}
