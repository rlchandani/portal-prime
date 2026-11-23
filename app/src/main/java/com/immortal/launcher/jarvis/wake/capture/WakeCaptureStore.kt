/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import android.content.Context
import android.util.Log
import java.io.File

/**
 * The on-device home for *Teach Jarvis your voice* clips. Everything lives in the app-specific external directory
 * `getExternalFilesDir("wake-capture")`, i.e. `/sdcard/Android/data/<pkg>/files/wake-capture/`, chosen so the owner
 * can copy the clips off with a plain `adb pull` — no root, no debuggable build — and so they are removed on
 * uninstall, need no storage permission, and are never in backups, the sync registry or fleet uploads (plan §3.2).
 *
 * The store enforces the quota and retention rules from [WakeCapturePlan]: a retention sweep on open, and a room check
 * before each take. Nothing is ever uploaded or logged beyond counts. All I/O is guarded so a bad file can never crash
 * the caller.
 */
internal class WakeCaptureStore private constructor(val dir: File) {
  /** The bytes currently used by all `.wav` and `.json` files under the capture directory. */
  fun usedBytes(): Long = clipFiles().sumOf { it.length() } + sidecarFiles().sumOf { it.length() }

  /** The number of wake/negative/room clips recorded so far (the only figure ever surfaced or logged). */
  fun clipCount(): Int = clipFiles().size

  /** True while one more clip of [captureMs] stays within the 200 MB quota. */
  fun hasRoomFor(captureMs: Long): Boolean =
      WakeCapturePlan.hasRoomFor(usedBytes(), WakeCapturePlan.clipBytes(captureMs))

  /**
   * Write one take: the WAV and its sidecar JSON, named from the prompt id with a timestamp so a redo never overwrites
   * an accepted take. Returns the WAV's file name on success, or null when it could not be written (the caller keeps
   * the prompt current so the owner can retry).
   */
  fun writeTake(entry: CaptureEntry, pcm: ByteArray): String? = runCatching {
    if (!dir.exists()) dir.mkdirs()
    val wav = File(dir, entry.clipFile)
    wav.writeBytes(WakeCaptureWriter.wav(pcm))
    File(dir, entry.clipFile.removeSuffix(WAV_EXT) + JSON_EXT).writeText(WakeCaptureWriter.sidecarJson(entry))
    entry.clipFile
  }.onFailure { Log.w(TAG, "could not write a capture take") }.getOrNull()

  /** The clips on disk as the quota/retention rules see them (name, size, recorded time). */
  fun storedClips(): List<StoredClip> =
      clipFiles().map { StoredClip(it.name, it.length(), it.lastModified()) }

  /** Delete clips older than the retention window; returns how many were removed. Safe to call on every open. */
  fun sweepExpired(nowMs: Long): Int {
    val expired = WakeCapturePlan.expired(storedClips(), nowMs)
    expired.forEach { delete(it.name) }
    if (expired.isNotEmpty()) Log.i(TAG, "retention: removed ${expired.size} expired capture clip(s)")
    return expired.size
  }

  /** Delete every recording and sidecar. Returns how many clips were removed. */
  fun deleteAll(): Int {
    val count = clipCount()
    (clipFiles() + sidecarFiles()).forEach { runCatching { it.delete() } }
    Log.i(TAG, "owner deleted all capture recordings ($count clip(s))")
    return count
  }

  private fun delete(clipName: String) {
    runCatching { File(dir, clipName).delete() }
    runCatching { File(dir, clipName.removeSuffix(WAV_EXT) + JSON_EXT).delete() }
  }

  private fun clipFiles(): List<File> = listing().filter { it.name.endsWith(WAV_EXT) }

  private fun sidecarFiles(): List<File> = listing().filter { it.name.endsWith(JSON_EXT) }

  private fun listing(): List<File> = runCatching { dir.listFiles()?.toList() }.getOrNull().orEmpty()

  companion object {
    const val DIR = "wake-capture"
    const val WAV_EXT = ".wav"
    const val JSON_EXT = ".json"
    private const val TAG = "WakeCapture"

    /** Open the store, or null when the external files dir is unavailable (e.g. storage ejected). */
    fun open(context: Context): WakeCaptureStore? {
      val dir = runCatching { context.getExternalFilesDir(DIR) }.getOrNull() ?: return null
      return WakeCaptureStore(dir)
    }

    /** The full on-device path, shown in the screen so the owner knows where `adb pull` reads from. */
    fun path(context: Context): String =
        runCatching { context.getExternalFilesDir(DIR)?.absolutePath }.getOrNull()
            ?: "/sdcard/Android/data/${context.packageName}/files/$DIR"
  }
}
