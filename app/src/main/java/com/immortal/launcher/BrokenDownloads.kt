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
 * And the update that was installed last: Android ends the app before it can remove that file itself.
 */
internal object BrokenDownloads {
  private const val TAG = "LeftoverCleanup"
  /** Longer than any download or install takes. */
  private val KEPT_MS = TimeUnit.DAYS.toMillis(1)
  private const val BYTES_PER_MB = 1024 * 1024

  data class Cleared(val files: Int, val bytes: Long)

  /** Reads and deletes files: background thread. [factsOf] an APK, and the version that is [installed] (0: not known). */
  fun clear(
      context: Context,
      factsOf: (File) -> OtaArchiveFacts? = { OtaDevice.archiveFacts(context, it) },
      installed: () -> Long = { OtaDevice.installedVersion(context).code },
  ) {
    val nowMs = System.currentTimeMillis()
    val updates = File(context.filesDir, OtaUpdater.APK_DIR)
    val cleared = listOfNotNull(
        clear(updates, nowMs) { isPart(it.name) },
        clear(context.cacheDir, nowMs) { isPart(it.name) || it.name.endsWith(".apk") },
        clearInstalled(context, updates, nowMs, factsOf, installed))
    val files = cleared.sumOf { it.files }
    if (files > 0) Log.i(TAG, "cleared $files files, ${cleared.sumOf { it.bytes } / BYTES_PER_MB} MB")
  }

  private fun clearInstalled(context: Context, updates: File, nowMs: Long, factsOf: (File) -> OtaArchiveFacts?,
      installed: () -> Long): Cleared? = runCatching {
    OtaUpdater.whileIdle(context) {
      clear(updates, nowMs) { it.name == OtaUpdater.APK_NAME && isInstalled(factsOf(it), context.packageName, installed()) }
    }
  }.onFailure { Log.w(TAG, "installed update not cleared", it) }.getOrNull()

  /** An APK that can't be read is kept. */
  private fun isInstalled(facts: OtaArchiveFacts?, packageName: String, installed: Long): Boolean =
      facts != null && facts.packageName == packageName && facts.versionCode in 1L..installed

  /** The files right in [folder] that are older than a day and [useless]. One dated ahead counts as new. */
  fun clear(folder: File, nowMs: Long, useless: (File) -> Boolean): Cleared {
    val real = folder.canonicalFile
    val sizes = real.listFiles().orEmpty().filter { isOld(it, nowMs) && isOwn(it) && useless(it) }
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
