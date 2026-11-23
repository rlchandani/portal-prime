/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * Finds the owner's side-loaded personal wake model(s) on the device, if any are staged. A model and its manifest are
 * a matched pair of files named for the wake word — `wake/hey_jarvis.{tflite,json}` and `wake/jarvis.{tflite,json}` —
 * so the owner can stage one per word and the loader picks the one that matches the setting ([WakeWord.stem]). The
 * legacy single-model name `custom.{tflite,json}` is still honoured as an un-named alias so a Portal staged before the
 * two-word split keeps working; its manifest's `wake_word` identifies which word it is. The personal models are never
 * bundled, committed or synced — they are pushed onto the owner's own Portals by hand (see wake/NOTICES.txt and the
 * training task's docs/private-wake-model-loading.md).
 *
 * Two locations are checked, internal first:
 *  1. `filesDir/wake/` — where an in-app "Install personal model" step would copy it (app-private, backed up never
 *     because the detector treats it as disposable: deleting it rolls straight back to the bundled model).
 *  2. `getExternalFilesDir("wake")/` — the app-specific external dir, so the owner can stage a model over plain USB
 *     `adb push` with no root and no debuggable build, then let the detector pick it up on next capture start.
 *
 * All methods swallow I/O errors and return null: a bad or unreadable file must never crash the detector.
 */
internal object WakeModelStore {
  const val DIR = "wake"

  /** The pre-split single-model name, kept as an un-named alias so an older staged Portal does not regress. */
  const val LEGACY_STEM = "custom"

  /** A matched model + manifest pair that both exist on disk. */
  internal data class Files(val model: File, val manifest: File)

  /**
   * Every staged personal model, in [stems] order (the chosen word first, then the other, then the [LEGACY_STEM]
   * alias). Each stem's pair is taken from the first location that holds both of its files; a stem with no complete
   * pair is skipped. Deduplicated by model path so an alias that resolves to the same file is not loaded twice.
   */
  fun locateAll(context: Context, stems: List<String>): List<Files> {
    val dirs = candidateDirs(context)
    val seen = HashSet<String>()
    return stems.mapNotNull { stem -> locate(dirs, stem) }
        .filter { seen.add(it.model.absolutePath) }
  }

  private fun locate(dirs: List<File>, stem: String): Files? = dirs
      .map { Files(File(it, "$stem.tflite"), File(it, "$stem.json")) }
      .firstOrNull { it.model.isFile && it.manifest.isFile }

  private fun candidateDirs(context: Context): List<File> = buildList {
    add(File(context.filesDir, DIR))
    runCatching { context.getExternalFilesDir(DIR) }.getOrNull()?.let(::add)
  }

  /** The manifest's text, or null when it can't be read. */
  fun readManifest(files: Files): String? = runCatching { files.manifest.readText() }.getOrNull()

  /** The lowercase hex sha-256 of the model file, or null when it can't be read. */
  fun modelSha256(files: Files): String? = runCatching {
    val digest = MessageDigest.getInstance("SHA-256")
    files.model.inputStream().use { input ->
      val buffer = ByteArray(BUFFER_BYTES)
      while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        digest.update(buffer, 0, n)
      }
    }
    digest.digest().joinToString("") { "%02x".format(it) }
  }.getOrNull()

  private const val BUFFER_BYTES = 8192
}
