/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Asking another app for its window (getRoot, rootInActiveWindow, a node's own methods) waits for that app's main thread,
 * for up to 5 s if it hangs. So what Android's window changes lead to asks here and not on our main thread, where an
 * alarm, a call or a doorbell card would stand still as long. One thread for all: behind a hanging app they wait in line.
 */
internal object ForeignWindows {
  /** Replaceable for tests, like [answer]. */
  @Volatile internal var worker: Executor = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
    Thread(task, "hearthpane-windows").apply { isDaemon = true }
  }
  private val main by lazy { Handler(Looper.getMainLooper()) }
  /** Back to the main thread. */
  @Volatile internal var answer: Executor = Executor { main.post(it) }
}

/** [look] on [ForeignWindows.worker], one at a time. However often it is asked for meanwhile, one more follows. Any thread. */
internal class OneLook(private val look: () -> Unit) {
  private var running = false
  private var again = false

  fun ask() {
    synchronized(this) {
      if (running) { again = true; return }
      running = true
    }
    ForeignWindows.worker.execute(::run)
  }

  private fun run() {
    try {
      look()
    } finally {
      val more = synchronized(this) { again.also { again = false; running = false } }
      if (more) ask()
    }
  }
}
