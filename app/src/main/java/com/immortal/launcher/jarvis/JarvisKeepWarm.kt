/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import android.content.Context
import android.os.SystemClock
import com.immortal.launcher.RemoteCompanionJarvis
import java.util.concurrent.atomic.AtomicLong

/**
 * A lightweight keep-warm for Floating Jarvis: when a Hearthpane screen comes up, at most every [MIN_INTERVAL_MS],
 * ask Jarvis to make sure its resident service is running. A tap after Android reclaimed Jarvis's process otherwise
 * pays a cold start (~750 ms to listening on Family instead of ~450 ms). It only starts the service's standby
 * (prewarm); the Vosk wake model stays unloaded (Jarvis loads it only on screen or with background wake on).
 */
internal object JarvisKeepWarm {
  const val MIN_INTERVAL_MS = 120_000L
  /**
   * A stage-1 "Hey Jarvis" crossing warms Jarvis while the speaker check and peak follow still run (~0.3–0.6 s head
   * start on the card). Crossings come in bursts (10–14/h on busy evenings), so at most one warm per this interval.
   */
  const val CANDIDATE_INTERVAL_MS = 20_000L
  /** While wake listens, re-warm this often so a wake after hours of idle still finds Jarvis warm (2.5 s card, 12-20). */
  const val IDLE_INTERVAL_MS = 600_000L
  private val lastMs = AtomicLong(0L)

  /** Whether a warm is due at [nowMs] after one at [lastMs] (0 = never), at most every [intervalMs]. Pure. */
  fun due(nowMs: Long, lastMs: Long, intervalMs: Long = MIN_INTERVAL_MS): Boolean =
      lastMs == 0L || nowMs - lastMs >= intervalMs

  /** A Hearthpane screen resumed. Main thread; the call itself runs on the companion IPC thread. */
  fun onScreenResumed(context: Context) = warmIfDue(context, MIN_INTERVAL_MS)

  /** Stage 1 heard a possible "Hey Jarvis" (before the speaker check). Any thread. */
  fun onWakeCandidate(context: Context) = warmIfDue(context, CANDIDATE_INTERVAL_MS)

  /** Wake is listening (the minute tick). Main thread. */
  fun onListening(context: Context) = warmIfDue(context, IDLE_INTERVAL_MS)

  private fun warmIfDue(context: Context, intervalMs: Long) {
    val now = SystemClock.elapsedRealtime()
    val last = lastMs.get()
    if (!due(now, last, intervalMs) || !lastMs.compareAndSet(last, now)) return
    RemoteCompanionJarvis.warm(context)
  }
}
