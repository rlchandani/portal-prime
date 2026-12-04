/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.photosync

/**
 * What Settings › Photo Frame › Sharing says about photo sync (owner, 2026-12-03: "how do you know
 * it worked? … when was the last time it synced … is there a schedule?"). Pure, unit-tested.
 */
internal object PhotoSyncStatusText {
  /** How often a Portal checks its album and tells the others, as the footer explains. */
  const val SCHEDULE = "Checks every minute, and right after a photo is added from the phone. " +
      "New photos usually reach your other Portals within a minute."

  /** The one-word-ish state at the top of the card. */
  fun headline(s: PhotoSync.Status): String = when {
    !s.enabled -> "Off"
    s.pending > 0 -> "Copying ${s.pending} ${plural(s.pending, "photo")}…"
    s.lastError != null -> "Trying again"
    s.peers.isEmpty() -> "Looking for your other Portals"
    else -> "In sync"
  }

  /** "19 photos" — the shared album on this Portal. */
  fun photos(s: PhotoSync.Status): String = "${s.photos} ${plural(s.photos, "photo")}"

  /** "just now", "4 min ago", "2 h ago", or "Not yet" before the first check of this session. */
  fun ago(atMs: Long, nowMs: Long): String {
    if (atMs <= 0) return "Not yet"
    val s = ((nowMs - atMs) / 1000).coerceAtLeast(0)
    return when {
      s < 60 -> "just now"
      s < 3600 -> "${s / 60} min ago"
      s < 86_400 -> "${s / 3600} h ago"
      else -> "${s / 86_400} d ago"
    }
  }

  /** The footer: the schedule, plus what changed this session and the last problem if there is one. */
  fun footer(s: PhotoSync.Status): String {
    val parts = mutableListOf(SCHEDULE)
    if (s.received > 0 || s.trashed > 0) {
      val got = if (s.received > 0) "${s.received} ${plural(s.received, "photo")} copied here" else null
      val gone = if (s.trashed > 0) "${s.trashed} moved to the trash" else null
      parts += "Since this Portal started: " + listOfNotNull(got, gone).joinToString(", ") + "."
    }
    s.lastError?.let { parts += "Last problem: $it. It retries on its own." }
    return parts.joinToString(" ")
  }

  private fun plural(n: Int, word: String) = if (n == 1) word else word + "s"
}
