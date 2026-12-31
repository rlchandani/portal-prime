/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/** What the release [versionCode] says it brings, and since when ([shownSinceMs], wall clock) it has been shown. */
internal data class OtaWhatsNew(val versionCode: Long, val notes: String, val shownSinceMs: Long? = null) {
  /** This record at [nowMs] with [installedVersionCode] running; null: forget it. */
  fun at(installedVersionCode: Long, nowMs: Long): OtaWhatsNew? {
    // Not installed yet, or its install failed: kept, and [textFor] shows nothing.
    if (versionCode > installedVersionCode) return this
    if (versionCode < installedVersionCode) return null
    // After a power cut the clock may be far behind: the week starts once it is right.
    if (nowMs < SavedRows.CLOCK_SET_MS) return this
    val since = shownSinceMs?.takeIf { it <= nowMs } ?: return copy(shownSinceMs = nowMs)
    return takeIf { nowMs - since < SHOWN_MS }
  }

  fun textFor(installedVersionCode: Long): String? = notes.takeIf { versionCode == installedVersionCode }

  companion object {
    const val SHOWN_MS = 7 * 24 * 60 * 60_000L
    private val SPACES = Regex("\\s+")

    /** Null when the release says nothing. */
    fun of(manifest: OtaManifest): OtaWhatsNew? =
        manifest.notes.replace(SPACES, " ").trim().takeIf { it.isNotEmpty() }?.let { OtaWhatsNew(manifest.versionCode, it) }
  }
}

/** Carries [OtaWhatsNew] over the restart an update ends in. Only [OtaUpdater] calls it. */
internal object OtaWhatsNewStore {
  private const val PREFS = "hearthpane_ota" // runtime state: never in a backup
  private const val KEY_CODE = "whats_new_code"
  private const val KEY_NOTES = "whats_new_notes"
  private const val KEY_SINCE = "whats_new_since"

  /** Right before [manifest] is installed. On disk when this returns: Android then ends this process. */
  @Synchronized
  fun installing(context: Context, manifest: OtaManifest) {
    write(context, OtaWhatsNew.of(manifest)).commit()
  }

  /** What to show with [installedVersionCode] running, or null. */
  @Synchronized
  fun current(context: Context, installedVersionCode: Long, nowMs: Long = System.currentTimeMillis()): String? {
    val saved = read(context) ?: return null
    val now = saved.at(installedVersionCode, nowMs)
    if (now != saved) write(context, now).apply()
    return now?.textFor(installedVersionCode)
  }

  private fun read(context: Context): OtaWhatsNew? {
    val p = prefs(context)
    val notes = p.getString(KEY_NOTES, null) ?: return null
    return OtaWhatsNew(p.getLong(KEY_CODE, 0L), notes, p.getLong(KEY_SINCE, 0L).takeIf { it > 0L })
  }

  private fun write(context: Context, value: OtaWhatsNew?) = prefs(context).edit().apply {
    if (value == null) remove(KEY_CODE).remove(KEY_NOTES)
    else putLong(KEY_CODE, value.versionCode).putString(KEY_NOTES, value.notes)
    val since = value?.shownSinceMs
    if (since == null) remove(KEY_SINCE) else putLong(KEY_SINCE, since)
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
