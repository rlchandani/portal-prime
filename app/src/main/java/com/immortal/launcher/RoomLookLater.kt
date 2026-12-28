/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Where [RoomLookSender]'s later posts run: they block on the network, so not on a shared timer. The one thread starts
 * with the first task, sleeps until the next one is due or a new one comes, and ends when nothing is left to do. (An
 * executor whose thread may end wakes it every few seconds for as long as a task waits.)
 */
internal class RoomLookLater(
    private val nowNs: () -> Long = System::nanoTime,
    private val wait: (Condition, Long) -> Unit = { changed, ns -> changed.awaitNanos(ns) },
    private val warn: (String) -> Unit = { Log.w("HearthpaneRoomLook", it) },
) {
  private class Task(val dueNs: Long, val work: () -> Unit)

  private val lock = ReentrantLock()
  private val changed = lock.newCondition()
  /** The next one first. */
  private var tasks: List<Task> = emptyList()
  private var worker: Thread? = null

  fun run(delayMs: Long, task: () -> Unit) {
    lock.withLock {
      tasks = (tasks + Task(nowNs() + TimeUnit.MILLISECONDS.toNanos(delayMs), task)).sortedBy { it.dueNs }
      changed.signal()
      if (worker != null) return
      val started = Thread({ work() }, THREAD)
      started.isDaemon = true
      worker = started
      started.start()
    }
  }

  private fun work() {
    var task = next()
    while (task != null) {
      runCatching(task).onFailure { warn("room picture task failed: ${it.javaClass.simpleName}") }
      task = next()
    }
  }

  /** Waits for the next task; null when there is none, and then this thread is done. */
  private fun next(): (() -> Unit)? {
    lock.lock()
    try {
      var first = tasks.firstOrNull()
      while (first != null) {
        val leftNs = first.dueNs - nowNs()
        if (leftNs <= 0) {
          tasks = tasks.drop(1)
          return first.work
        }
        wait(changed, leftNs)
        first = tasks.firstOrNull()
      }
      worker = null
      return null
    } finally {
      lock.unlock()
    }
  }

  companion object {
    const val THREAD = "hearthpane-room-look-later"
  }
}
