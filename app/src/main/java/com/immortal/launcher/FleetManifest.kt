/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.json.JSONObject

/**
 * Lifetime of the external `agent.json` that hands the fleet token to the provisioning kit.
 *
 * Found in the 2026-12 audit: it stayed in Android/data for good, where any app with legacy
 * storage access could read the token. The kit polls for about 15 seconds after it asks, so the
 * file now lives for [WINDOW_MS]. Losing the token would lock the owner out remotely, so a copy is
 * deleted only after the same token has been read back from the private preferences file on disk.
 */
internal object FleetManifest {
  const val WINDOW_MS = 120_000L
  private val STORED_TOKEN = Regex("<string name=\"token\">([^<]+)</string>")

  /** Delete [manifest] when due. Returns the delay before another try, or null when it is gone. */
  fun retire(manifest: File, preferences: File, liveToken: String?, now: Long,
      markExposed: () -> Boolean): Long? {
    if (!manifest.exists()) return null
    val age = now - manifest.lastModified()
    if (age in 0 until WINDOW_MS) return WINDOW_MS - age
    val stored = storedToken(preferences)
    if (stored == null || stored != liveToken) return WINDOW_MS
    val published = runCatching { JSONObject(manifest.readText()).optString("token") }
        .getOrDefault(stored) // unreadable: assume it held ours
    // A token we don't hold may be the owner's only copy; keep it rather than guess.
    if (published.isNotBlank() && published != stored) return WINDOW_MS
    // Recorded first, so a crash in between cannot lose the fact that this token was readable.
    if (published.isNotBlank() && !markExposed()) return WINDOW_MS
    return if (manifest.delete()) null else WINDOW_MS
  }

  /** The token as it is on disk, or null while Android is part-way through replacing the file. */
  private fun storedToken(preferences: File): String? {
    if (File(preferences.path + ".bak").exists()) return null
    return runCatching { STORED_TOKEN.find(preferences.readText())?.groupValues?.get(1) }.getOrNull()
  }
}
