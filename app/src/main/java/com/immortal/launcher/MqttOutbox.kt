/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The one thread every MQTT socket write runs on. Hub listeners, broadcast receivers and sensor
 * callbacks fire on the main thread, where a socket write throws NetworkOnMainThreadException.
 * One worker also keeps writes in the order they were asked for, so a teardown queued last really
 * is the last thing the broker hears.
 */
internal class MqttOutbox(private val onFailure: (Throwable) -> Unit) {
  private val worker =
      Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mqtt-out").apply { isDaemon = true } }

  @Volatile private var closed = false

  /** Queue [write], optionally [delayMs] from now. Dropped once [finish] was called. */
  fun send(delayMs: Long = 0L, write: () -> Unit) {
    if (!closed) schedule(delayMs, write)
  }

  /**
   * Run [last] after everything already due, then stop: new and still-delayed writes are dropped.
   * Waits up to [waitMs] so a teardown can reach the broker before the process may go away.
   */
  fun finish(waitMs: Long, last: () -> Unit) {
    closed = true
    schedule(0L) { try { last() } finally { worker.shutdownNow() } }
    runCatching { worker.awaitTermination(waitMs, TimeUnit.MILLISECONDS) }
  }

  private fun schedule(delayMs: Long, write: () -> Unit) {
    // Rejected only after finish(): the publisher has stopped and there is nobody left to tell.
    runCatching {
      worker.schedule({ runCatching(write).onFailure(onFailure) }, delayMs, TimeUnit.MILLISECONDS)
    }
  }
}
