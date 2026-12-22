/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A thread of its own for reading what photo files say about themselves, so a NAS that stops answering holds up no
 * caption lookup, weather or photo. One read at a time. A read still going after [limitMs] when the next photo asks is
 * left behind (interrupted, its thread ends when the NAS lets go) and the next one gets a fresh thread; with
 * [maxLeftBehind] of those still stuck, nothing more is read until one returns.
 */
internal class PhotoReadLane(
    private val nowMs: () -> Long,
    private val limitMs: Long = 8_000L,
    private val maxLeftBehind: Int = 2,
    private val newWorker: () -> ExecutorService = {
      Executors.newSingleThreadExecutor { Thread(it, "photo-data").apply { isDaemon = true } }
    },
) : AutoCloseable {
  private class Lane(val worker: ExecutorService) {
    var startedAt: Long? = null
    var leftBehind = false
  }

  private val lock = Any()
  private var lane: Lane? = null
  private var stuck = 0
  private var closed = false

  /** False when it is not taken: closed, or too many earlier reads are still stuck. */
  fun submit(read: () -> Unit): Boolean = synchronized(lock) {
    if (closed) return false
    lane?.let { old ->
      val started = old.startedAt
      if (started != null && nowMs() - started > limitMs) {
        old.leftBehind = true
        stuck++
        old.worker.shutdownNow()
        lane = null
      }
    }
    if (lane == null && stuck >= maxLeftBehind) return false
    val on = lane ?: Lane(newWorker()).also { lane = it }
    on.worker.execute {
      val go = synchronized(lock) { (!closed && !on.leftBehind).also { if (it) on.startedAt = nowMs() } }
      // An unreadable photo shows no caption; it must never take the launcher down with this thread.
      if (go) try { read() } catch (_: Exception) {} finally {
        synchronized(lock) { on.startedAt = null; if (on.leftBehind) stuck-- }
      }
    }
    true
  }

  override fun close() = synchronized(lock) {
    closed = true
    lane?.worker?.shutdownNow()
    lane = null
  }
}
