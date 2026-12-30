/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.util.Log
import java.io.File
import java.io.IOException

/**
 * [SavedRows] for a store with a file of its own: a damaged file is kept beside it before the next save, for
 * [SavedRows.KEPT_MS] at most. The log never has what was saved, nor an error's message, which may quote it.
 *
 * Accepted: a reminder, chore or list item deleted by the household leaves its text in that copy until the copy goes.
 * It never leaves this Portal: neither the backup nor the sync has it.
 */
internal object SavedFiles {
  private const val ASIDE = ".unreadable"

  /** Files in the app's folder whose damaged copy is kept. */
  val NAMES = listOf("household_list.json", "household_chores.json", "household_reminders.json", "slideshow_positions.json",
      "photo_sync/state.json", "control_center_plan.json")

  fun aside(file: File) = File(file.path + ASIDE)

  /** Part of [file] can't be read: a copy is kept and what can be read goes on. Once for each such file. */
  fun keepDamaged(file: File, tag: String) {
    try {
      val bytes = file.readBytes()
      val kept = aside(file)
      if (kept.isFile && kept.readBytes().contentEquals(bytes)) return
      kept.writeBytes(bytes)
      Log.w(tag, "${file.name} is damaged: what can be read stays, the old file is kept as ${kept.name}")
    } catch (e: IOException) {
      Log.w(tag, "${file.name} is damaged and couldn't be kept (${e.javaClass.simpleName})")
    }
  }

  /** Nothing in [file] can be read: it is moved away, and the store starts empty. */
  fun setAside(file: File, tag: String, why: Throwable) {
    val kept = aside(file)
    val moved = file.renameTo(kept) && kept.setLastModified(System.currentTimeMillis())
    Log.w(tag, "${file.name} is unreadable (${why.javaClass.simpleName}); starting empty, " +
        if (moved) "the old file is kept as ${kept.name}" else "the old file couldn't be moved")
  }

  fun dropOld(folder: File, nowMs: Long = System.currentTimeMillis()) {
    if (nowMs < SavedRows.CLOCK_SET_MS) return
    for (name in NAMES) {
      val kept = aside(File(folder, name))
      if (!kept.isFile) continue
      if (kept.lastModified() < SavedRows.CLOCK_SET_MS - SavedRows.KEPT_MS) kept.setLastModified(nowMs) // kept while the clock was behind
      else if (nowMs - kept.lastModified() >= SavedRows.KEPT_MS && !kept.delete())
        Log.w("SavedFiles", "${kept.name} couldn't be deleted")
    }
  }
}
