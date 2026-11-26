/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.monitor

import android.content.Context
import android.util.Log
import com.immortal.launcher.jarvis.wake.capture.StoredClip
import com.immortal.launcher.jarvis.wake.capture.WakeCaptureWriter
import org.json.JSONObject
import java.io.File

/**
 * The thin Android home for wake-monitor (dry-run) snippets. All the policy — the probe, the ring size, the 100 MB cap
 * and the 7-day retention — lives in the JVM-tested [WakeMonitorPlan] and [MonitorRing]; this class only does the I/O:
 * buffer the raw pre-AGC audio, and on a candidate false-fire write a short WAV + sidecar JSON into
 * `files/wake-capture/trial/` (same app-specific external dir as the capture clips, so `adb pull` reaches it with no
 * root and it is removed on uninstall, never backed up, never uploaded).
 *
 * Nothing but counts and the score/gain numbers is ever logged or stored — no transcripts and no words. All file I/O
 * is guarded so a bad write can never crash the capture thread.
 */
internal class WakeMonitor private constructor(private val dir: File) {
  /** The last ~[WakeMonitorPlan.SNIPPET_MS] of PCM, fed from the capture loop AS the model sees it (post-AGC gain). */
  val ring = MonitorRing(WakeMonitorPlan.ringCapacityBytes())

  /** Start a fresh session: drop any buffered audio and delete snippets past the retention window. */
  fun onSessionStart(nowMs: Long) {
    ring.reset()
    sweepExpired(nowMs)
  }

  /**
   * A candidate false-fire crossed the probe: save the buffered pre-AGC window as a WAV + sidecar, unless the 100 MB
   * cap would be crossed. Returns true when a snippet was written. Counts/score only — never words.
   */
  fun saveSnippet(score: Float, gain: Float, wallClockMs: Long, wakeWord: String): Boolean = runCatching {
    val pcm = ring.snapshot()
    if (pcm.isEmpty()) return false
    val clipBytes = WakeMonitorPlan.clipBytes(pcm.size)
    if (!WakeMonitorPlan.hasRoomFor(usedBytes(), clipBytes)) {
      Log.i(TAG, "WAKE MONITOR: snippet skipped, trial directory at the ${WakeMonitorPlan.QUOTA_BYTES / (1024 * 1024)} MB cap")
      return false
    }
    if (!dir.exists()) dir.mkdirs()
    val base = "wouldfire-$wallClockMs"
    File(dir, "$base.wav").writeBytes(WakeCaptureWriter.wav(pcm))
    File(dir, "$base.json").writeText(sidecar(score, gain, wallClockMs, wakeWord, pcm.size))
    Log.i(TAG, "WAKE MONITOR: saved snippet #${clipCount()} (${pcm.size} pcm bytes)")
    true
  }.onFailure { Log.w(TAG, "WAKE MONITOR: could not write a snippet") }.getOrDefault(false)

  /** The score/gain/timestamp sidecar the training task reads next to each snippet. No words, no ids. */
  private fun sidecar(score: Float, gain: Float, wallClockMs: Long, wakeWord: String, pcmBytes: Int): String =
      JSONObject().apply {
        put("kind", "would_fire")
        put("score", score.toDouble())
        put("gain", gain.toDouble())
        put("probe", WakeMonitorPlan.PROBE_CUTOFF.toDouble())
        put("timestamp_ms", wallClockMs)
        put("wake_word", wakeWord)
        put("sample_rate", WakeMonitorPlan.SAMPLE_RATE)
        put("pcm_bytes", pcmBytes)
      }.toString(2)

  /** Delete snippets older than the retention window; returns how many were removed. */
  fun sweepExpired(nowMs: Long): Int {
    val expired = WakeMonitorPlan.expired(storedClips(), nowMs)
    expired.forEach { delete(it.name) }
    if (expired.isNotEmpty()) Log.i(TAG, "WAKE MONITOR retention: removed ${expired.size} expired snippet(s)")
    return expired.size
  }

  /** The number of snippets on disk (the only figure surfaced). */
  fun clipCount(): Int = clipFiles().size

  fun usedBytes(): Long = listing().sumOf { it.length() }

  private fun delete(name: String) {
    runCatching { File(dir, name).delete() }
    runCatching { File(dir, name.removeSuffix(WAV_EXT) + JSON_EXT).delete() }
  }

  private fun storedClips(): List<StoredClip> =
      clipFiles().map { StoredClip(it.name, it.length(), it.lastModified()) }

  private fun clipFiles(): List<File> = listing().filter { it.name.endsWith(WAV_EXT) }

  private fun listing(): List<File> = runCatching { dir.listFiles()?.toList() }.getOrNull().orEmpty()

  companion object {
    private const val TAG = "HearthpaneWake"
    private const val WAV_EXT = ".wav"
    private const val JSON_EXT = ".json"

    /** Open the trial store, or null when the external files dir is unavailable (e.g. storage ejected). */
    fun open(context: Context): WakeMonitor? {
      val dir = runCatching { File(context.getExternalFilesDir(null), WakeMonitorPlan.DIR) }.getOrNull() ?: return null
      return WakeMonitor(dir)
    }

    /** The full on-device path, so an operator knows where `adb pull` reads the snippets from. */
    fun path(context: Context): String =
        runCatching { File(context.getExternalFilesDir(null), WakeMonitorPlan.DIR).absolutePath }.getOrNull()
            ?: "/sdcard/Android/data/${context.packageName}/files/${WakeMonitorPlan.DIR}"
  }
}
