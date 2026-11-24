/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.monitor

import com.immortal.launcher.jarvis.wake.capture.StoredClip
import com.immortal.launcher.jarvis.wake.capture.WakeCaptureWriter

/**
 * The pure plan behind *wake monitor* (dry-run) mode: the low probe that marks a candidate false-fire, the raw-snippet
 * format, and the storage quota / retention rules for the trial directory. No I/O and no Android types, so every rule
 * is JVM-tested ([WakeMonitorPlanTest]).
 *
 * Monitor mode measures how often the wake model *would* fire on ordinary in-room conversation — without ever opening
 * Jarvis. The probe sits deliberately far below any model cutoff so the trial captures the whole near-miss envelope,
 * and each crossing saves a short pre-AGC snippet as a retraining hard-negative. Snippets live on the Portal only,
 * never uploaded, and are copied off over USB (same app-specific external dir as [WakeCaptureWriter] clips).
 *
 * The snippet format is fixed to the detector's own input so the training can reproduce the device pipeline: raw
 * 16 kHz mono 16-bit PCM, written *before* any pre-gain (WakeAgc) so the trainer applies its own gain.
 */
internal object WakeMonitorPlan {
  const val SAMPLE_RATE = 16_000
  const val CHANNELS = 1
  const val BITS_PER_SAMPLE = 16

  /**
   * The LOW probe: a smoothed score at or above this is a candidate false-fire worth capturing. Deliberately well
   * below the bundled model's 0.5 cutoff (and far below the published 0.97) so the trial sees the full score envelope
   * of real conversation, not only the rare crossings of the real cutoff.
   */
  const val PROBE_CUTOFF = 0.40f

  /** The raw snippet saved around each candidate: a trailing ring of this much pre-AGC audio. */
  const val SNIPPET_MS = 2_500L

  /** Hard cap on everything under the trial directory. A snippet is skipped before it would cross it. */
  const val QUOTA_BYTES = 100L * 1024 * 1024

  /** Snippets auto-delete once older than this, so a forgotten trial never lingers on the Portal. */
  const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000

  /** The subdirectory under `files/` the trial writes to: `files/wake-capture/trial/` (adb-pull friendly). */
  const val DIR = "wake-capture/trial"

  /** A candidate false-fire: the smoothed [mean] crossed (reached) the low probe. Pure. */
  fun wouldFire(mean: Float): Boolean = mean >= PROBE_CUTOFF

  /**
   * One snippet per candidate burst: fire only on the rising edge, when [mean] reaches the probe having been below it
   * on the [previousMean] step. Keeps a score that lingers above the probe from writing a snippet every 30 ms. Pure.
   */
  fun isRisingEdge(previousMean: Float, mean: Float): Boolean =
      wouldFire(mean) && !wouldFire(previousMean)

  /** The bytes a ring of [captureMs] occupies as 16 kHz mono 16-bit PCM (always an even, sample-aligned count). */
  fun ringCapacityBytes(captureMs: Long = SNIPPET_MS): Int {
    val samples = SAMPLE_RATE.toLong() * captureMs / 1000
    return (samples * (BITS_PER_SAMPLE / 8) * CHANNELS).toInt()
  }

  /** The bytes one snippet of [pcmBytes] raw PCM occupies once a 44-byte WAV header is added. */
  fun clipBytes(pcmBytes: Int): Long = WakeCaptureWriter.WAV_HEADER_BYTES + pcmBytes.toLong()

  /** True while [currentBytes] plus one more [nextClipBytes] snippet stays within [QUOTA_BYTES]. */
  fun hasRoomFor(currentBytes: Long, nextClipBytes: Long): Boolean =
      currentBytes >= 0 && nextClipBytes >= 0 && currentBytes + nextClipBytes <= QUOTA_BYTES

  /** The clips older than [RETENTION_MS] at [nowMs]: the ones a retention sweep deletes. */
  fun expired(clips: List<StoredClip>, nowMs: Long): List<StoredClip> =
      clips.filter { nowMs - it.epochMs >= RETENTION_MS }
}
