/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import java.io.File

/**
 * Finds and loads the owner's side-loaded stage-2 wake verifier, if one is staged. It is a single JSON file
 * `wake/verifier.json` (portable scaler + logistic-regression numbers — see [WakeVerifier]), staged by hand exactly
 * like the personal wake model ([WakeModelStore]): the same two locations are checked, internal first —
 *  1. `filesDir/wake/`             — app-private
 *  2. `getExternalFilesDir("wake")/` — the plain `adb push` target
 *
 * The verifier is owner-specific and must never be bundled, committed, synced or shipped. When none is staged [load]
 * returns null and the detector stays stage-1 only (no regression). All I/O is swallowed: a bad or unreadable file
 * must never crash the detector.
 */
internal object WakeVerifierStore {
  const val FILE = "verifier.json"

  /** The staged verifier, or null when none is present / readable / valid. */
  fun load(context: Context): WakeVerifier? {
    val file = locate(context) ?: return null
    val json = runCatching { file.readText() }.getOrNull() ?: return null
    return WakeVerifier.fromJson(json)
  }

  /** The first candidate directory that holds [FILE], or null. */
  fun locate(context: Context): File? = candidateDirs(context)
      .map { File(it, FILE) }
      .firstOrNull { it.isFile }

  private fun candidateDirs(context: Context): List<File> = buildList {
    add(File(context.filesDir, WakeModelStore.DIR))
    runCatching { context.getExternalFilesDir(WakeModelStore.DIR) }.getOrNull()?.let(::add)
  }
}
