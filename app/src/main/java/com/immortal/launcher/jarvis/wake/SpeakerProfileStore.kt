/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Reads and writes the household's speaker profiles (`filesDir/wake/speaker-enrollment.json`, [SpeakerEnrollment]
 * format). A legacy side-loaded file (internal or external) is read too and, on the first on-device change, carried
 * over as its own profile. Writes are atomic (temp file + rename) and serialised process-wide, so an implicit
 * adoption on the wake thread and an enrollment in Settings never interleave. Only embeddings are stored.
 */
internal object SpeakerProfileStore {
  private const val TAG = "HearthpaneWake"
  private val lock = Any()

  /** Where on-device writes go. */
  fun file(context: Context): File = File(File(context.filesDir, WakeModelStore.DIR), SpeakerEnrollment.FILE)

  /** The staged profiles, or null when none (or the file is invalid: logged). */
  fun load(context: Context): SpeakerProfiles? = synchronized(lock) { loadLocked(context) }

  /** Who is enrolled: (id, name) in enrollment order. */
  fun people(context: Context): List<Pair<String, String>> = load(context)?.people?.map { it.id to it.name }.orEmpty()

  /**
   * Apply [change] to the current profiles (null if none) and persist the result: written when it has people,
   * every staged file deleted when nobody is left ("Forget my voice" removes side-loaded copies too). Returns the new
   * profiles, or null on failure / nobody left.
   */
  fun update(context: Context, change: (SpeakerProfiles?) -> SpeakerProfiles?): SpeakerProfiles? = synchronized(lock) {
    runCatching {
      // A legacy file's inline cohort is the bundled one rounded to 9 digits: rebase so what is written is consistent.
      val current = loadLocked(context)?.let { SpeakerProfiles(SpeakerAssets.cohort(context), it.threshold, it.topN, it.people) }
      val next = change(current)
      if (next == null || next.people.isEmpty()) {
        stagedFiles(context).forEach { it.delete() }
        null
      } else {
        write(file(context), SpeakerEnrollment.encode(next))
        next
      }
    }.onFailure { Log.w(TAG, "speaker profiles not saved: ${it.message}") }.getOrNull()
  }

  /** A fresh, empty household over the bundled cohort at the PREREG threshold. */
  fun empty(context: Context): SpeakerProfiles =
      SpeakerProfiles(SpeakerAssets.cohort(context), SpeakerEnrollment.PREREG_THRESHOLD, SpeakerScore.TOP_N, emptyList())

  private fun loadLocked(context: Context): SpeakerProfiles? {
    val f = SpeakerVerifier.locate(context) ?: return null
    return SpeakerEnrollment.parseProfiles(f.readText()) { SpeakerAssets.cohort(context) }
        .onFailure { Log.w(TAG, "speaker enrollment rejected: ${it.message}") }.getOrNull()
  }

  private fun stagedFiles(context: Context): List<File> = buildList {
    add(file(context))
    runCatching { context.getExternalFilesDir(WakeModelStore.DIR) }.getOrNull()?.let { add(File(it, SpeakerEnrollment.FILE)) }
  }.filter { it.isFile }

  private fun write(target: File, text: String) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, target.name + ".tmp")
    tmp.writeText(text)
    check(tmp.renameTo(target)) { "rename failed" }
  }
}
