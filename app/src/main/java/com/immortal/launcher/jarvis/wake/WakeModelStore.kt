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
 * Finds the owner's side-loaded personal wake model on the device, if one is staged. The model and its manifest are a
 * matched pair of files, `custom.tflite` + `custom.json`, in a private `wake/` directory. The personal model is never
 * bundled, committed or synced — it is pushed onto the owner's own Portals by hand (see wake/NOTICES.txt and the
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
  const val MODEL_FILE = "custom.tflite"
  const val MANIFEST_FILE = "custom.json"

  /** A matched model + manifest pair that both exist on disk. */
  internal data class Files(val model: File, val manifest: File)

  /** The first location that holds both files, or null when no personal model is staged. */
  fun locate(context: Context): Files? = candidateDirs(context)
      .map { Files(File(it, MODEL_FILE), File(it, MANIFEST_FILE)) }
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
