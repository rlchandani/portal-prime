/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/** Settings › Home Screen › Show the note from Tools on Home. Off by default and per Portal. */
internal object NoteOnHomeConfig {
  internal const val PREFS = "immortal_note_on_home"
  private const val KEY_ENABLED = "enabled"

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()
}

/**
 * Puts the note saved in Tools › Notes on this Portal's Home, among the notes shared from phones: the same card, the
 * same rule for guests, the same 4:00 AM. [NotesConfig] keeps the text itself, so leaving Home never loses it.
 */
internal object NoteOnHome {
  /** After "Save note" with its [text], and after "Clear note" with none. Does nothing while the switch is off. */
  @Synchronized
  fun saved(c: Context, text: String) {
    if (NoteOnHomeConfig.load(c).enabled) HomeNoteStore.replaceLocal(c, text)
  }

  /** Switched off: the note leaves Home. Switched on: Home waits for the next save. */
  @Synchronized
  fun settingsChanged(c: Context) {
    if (!NoteOnHomeConfig.load(c).enabled) HomeNoteStore.replaceLocal(c, "")
  }
}
