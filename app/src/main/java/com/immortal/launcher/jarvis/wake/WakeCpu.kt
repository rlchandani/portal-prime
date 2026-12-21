/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.os.Process
import android.os.SystemClock

/**
 * What always-on listening costs, measured on the device: the capture thread's own CPU time
 * ([android.os.Debug.threadCpuTimeNanos], sampled by that thread) and the whole launcher process's
 * ([Process.getElapsedCpuTime]), each as a percent of one core over the last [WINDOW_MS]. Reported by fleet
 * `wake_engine` so the cost can be read remotely — Family showed load ~8 vs Living ~2.8 (2026-12-21) and /proc isn't
 * readable over fleet. Numbers only.
 */
internal object WakeCpu {
  const val WINDOW_MS = 60_000L
  private const val NANOS_PER_MS = 1_000_000.0
  private const val PERCENT = 100.0

  /** CPU [cpuNanos] spent over [wallMs] as a percent of one core; null for an empty or invalid window. Pure. */
  fun percent(cpuNanos: Long, wallMs: Long): Double? =
      if (wallMs <= 0L || cpuNanos < 0L) null else cpuNanos / NANOS_PER_MS / wallMs * PERCENT

  /** Whether a window that began at [sinceMs] is complete at [nowMs]. Pure. */
  fun due(nowMs: Long, sinceMs: Long): Boolean = nowMs - sinceMs >= WINDOW_MS

  @Volatile var capturePercent: Double? = null
    private set
  @Volatile var processPercent: Double? = null
    private set

  private var windowStartMs = 0L
  private var windowThreadNanos = 0L
  private var windowProcessMs = 0L

  /** Called by the capture thread once per frame; samples at most once per [WINDOW_MS]. Capture thread only. */
  fun onCaptureFrame() {
    val now = SystemClock.uptimeMillis()
    if (windowStartMs == 0L) return startWindow(now)
    if (!due(now, windowStartMs)) return
    val wall = now - windowStartMs
    capturePercent = percent(android.os.Debug.threadCpuTimeNanos() - windowThreadNanos, wall)
    processPercent = percent((Process.getElapsedCpuTime() - windowProcessMs) * NANOS_PER_MS.toLong(), wall)
    startWindow(now)
  }

  /** A new capture session (a different thread may run it): start a fresh window. Capture thread. */
  fun onSessionStart() {
    windowStartMs = 0L
  }

  private fun startWindow(now: Long) {
    windowStartMs = now
    windowThreadNanos = android.os.Debug.threadCpuTimeNanos()
    windowProcessMs = Process.getElapsedCpuTime()
  }
}
