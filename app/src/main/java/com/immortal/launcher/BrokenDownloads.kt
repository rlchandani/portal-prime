/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Downloads that a power cut or the end of the app broke off. The next one takes a new name, so nothing else removes
 * them. Only from the two folders that nobody but the app uses: the updater's and the cache, where the Store's APKs go.
 */
internal object BrokenDownloads {
  private const val TAG = "LeftoverCleanup"
  /** Longer than any download or install takes. */
  private val KEPT_MS = TimeUnit.DAYS.toMillis(1)
  private const val BYTES_PER_MB = 1024 * 1024

  data class Cleared(val files: Int, val bytes: Long)

  /** Reads and deletes files: background thread. */
  fun clear(context: Context) {
    val nowMs = System.currentTimeMillis()
    val parts = clear(File(context.filesDir, OtaUpdater.APK_DIR), nowMs, ::isPart)
    val cache = clear(context.cacheDir, nowMs) { isPart(it) || it.endsWith(".apk") }
    val files = parts.files + cache.files
    if (files > 0) Log.i(TAG, "cleared $files files, ${(parts.bytes + cache.bytes) / BYTES_PER_MB} MB")
  }

  /** The files right in [folder] that are [broken] by name and older than a day. One dated ahead counts as new. */
  fun clear(folder: File, nowMs: Long, broken: (String) -> Boolean): Cleared {
    val real = folder.canonicalFile
    val sizes = real.listFiles().orEmpty().filter { broken(it.name) && isOld(it, nowMs) && isOwn(it) }
        .mapNotNull { file -> file.length().takeIf { file.delete() } }
    return Cleared(sizes.size, sizes.sum())
  }

  fun isPart(name: String): Boolean =
      name.startsWith(FleetUploadWriter.PART_PREFIX) && name.endsWith(FleetUploadWriter.PART_SUFFIX)

  /** A date of 0 is none. */
  private fun isOld(file: File, nowMs: Long): Boolean = file.lastModified().let { it > 0L && nowMs - it > KEPT_MS }

  /** A plain file, not a link to one elsewhere. */
  private fun isOwn(file: File): Boolean = file.isFile && file.canonicalFile == file
}
