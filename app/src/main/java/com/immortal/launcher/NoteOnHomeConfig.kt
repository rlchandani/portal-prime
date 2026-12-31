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
  private const val KEY_MEMO = "memo_enabled"

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()

  /** A voice memo recorded in Tools › Notes is announced on Home ([MemoOnHome]). A switch of its own, off by default. */
  fun memoEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_MEMO, false)

  fun setMemoEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_MEMO, on).apply()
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

/**
 * "A voice memo is waiting" on this Portal's Home, beside the written note and with the same card, guest rule, 4:00 AM
 * and Undo. Home only announces it: the recording stays in Tools › Notes, also when the line is dismissed.
 */
internal object MemoOnHome {
  /** Which recording is saved. A new one always differs; one that failed leaves the old file as it was. */
  data class Saved(val at: Long, val bytes: Long)

  fun saved(c: Context): Saved? =
      if (NotesConfig.hasAudioNote(c)) NotesConfig.audioFile(c).let { Saved(it.lastModified(), it.length()) } else null

  /**
   * After a recording was stopped or a memo deleted: compares with [before] once the file is final. Asked through an
   * [AudioNote] of its own, because the page's one drops its answers when the page is left, and still saves.
   */
  fun afterAudioWork(c: Context, before: Saved?) {
    if (NoteOnHomeConfig.memoEnabled(c)) AudioNote(c).hasMemoAsync { settled(c, before) }
  }

  @Synchronized
  fun settled(c: Context, before: Saved?) {
    if (!NoteOnHomeConfig.memoEnabled(c)) return
    val now = saved(c)
    if (now != before) HomeNoteStore.replaceMemo(c, waiting = now != null)
  }

  /** Switched off: the line leaves Home. Switched on: Home waits for the next recording. */
  @Synchronized
  fun settingsChanged(c: Context) {
    if (!NoteOnHomeConfig.memoEnabled(c)) HomeNoteStore.replaceMemo(c, waiting = false)
  }
}
