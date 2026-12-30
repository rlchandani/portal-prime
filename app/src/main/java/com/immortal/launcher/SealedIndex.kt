/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * The index of a folder of sealed files (video messages). A sealed file doesn't say whose it is, so without its row it
 * can't be shown, but an index that can't be read must never delete it. The damaged index is moved aside
 * ([SavedFiles.aside]); while it is there, sealed files from before it without a row stay until they are [keepMs] old by
 * their own date. The index moved aside goes after [keepMs] too, when none of them is left.
 *
 * Ages count only time that a steady clock measured: [look] says what the clock did since the last time, [looked] writes
 * that down beside the index.
 */
internal class SealedIndex(private val sealed: String, private val keepMs: Long, private val tag: String) {
  /** The index can't be read and couldn't be moved aside: nothing without a row is deleted, nothing written over it. */
  @Volatile private var stuck = false
  /** The last look, while it couldn't be written down. */
  @Volatile private var unsaved: Look? = null

  /** [lastMs]: the clock at the last look, if known. [uncountedMs]: what doesn't count in the age of a file without a row. */
  class Look(val lastMs: Long?, val uncountedMs: Long)

  private fun aside(dir: File) = SavedFiles.aside(File(dir, NAME))

  /** What the index in [dir] has, or can still say; [text] reads it. Once per process, before any [sweep]. */
  fun <T : Any> load(dir: File, text: () -> String, decode: (String?) -> SavedRows.Read<T>): List<T> {
    val raw = readOrNull(text)
    if (raw == null && !File(dir, NAME).exists()) {
      // A new index that never got written after the old one was moved aside: that one still counts.
      if (aside(dir).isFile) return decode(readOrNull { aside(dir).readText() }).rows
      if (dir.listFiles().orEmpty().any { it.name.endsWith(sealed) }) setAside(dir, readable = 0)
      return emptyList()
    }
    val found = raw?.takeIf { it.isNotBlank() }?.let(decode)
    if (found != null && !found.damaged) return found.rows
    val rows = found?.rows.orEmpty()
    setAside(dir, rows.size)
    // The first read may only have failed for a moment.
    return if (raw != null || stuck) rows else decode(readOrNull { aside(dir).readText() }).rows
  }

  private fun readOrNull(text: () -> String): String? = try {
    text()
  } catch (e: IOException) {
    null
  }

  private fun setAside(dir: File, readable: Int) {
    val index = File(dir, NAME)
    val kept = aside(dir)
    val done = if (index.exists()) index.renameTo(kept) else mark(kept)
    // Never before a message that is already here, even with a clock that is behind at boot.
    val newest = dir.listFiles().orEmpty().filter { it.name.endsWith(sealed) }.maxOfOrNull { it.lastModified() } ?: 0L
    if (done) kept.setLastModified(maxOf(System.currentTimeMillis(), newest))
    stuck = !done
    Log.w(tag, "message index unreadable: $readable entries could be read, no message is deleted for it, " +
        if (done) "the old index is kept as ${kept.name}" else "the old index couldn't be moved")
  }

  /** There is no index to move: an empty file says from when on the index is right again. */
  private fun mark(kept: File): Boolean = try {
    kept.createNewFile() || kept.isFile
  } catch (e: IOException) {
    false
  }

  /** Before the index is written. False while that would lose the old one. */
  fun mayWrite(dir: File): Boolean {
    if (stuck) setAside(dir, readable = 0)
    return !stuck
  }

  /** Before the rows get their ages. */
  fun look(dir: File, nowMs: Long): Look {
    val last = unsaved ?: saved(dir)
    return Look(last.lastMs, (last.uncountedMs + jump(last.lastMs, nowMs)).coerceAtLeast(0L))
  }

  private fun saved(dir: File): Look {
    val words = readOrNull { File(dir, CLOCK).takeIf { it.isFile }?.readText().orEmpty() }.orEmpty().trim().split(' ')
    // Before the clock was written down: when the index was last saved.
    val last = words[0].toLongOrNull() ?: File(dir, NAME).lastModified().takeIf { it > 0L }
    return Look(last, words.getOrNull(1)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L)
  }

  /**
   * After the rows were saved with their new ages ([rowsSaved]; if not, this is only remembered, as they are).
   * [rowsUncountedMs]: the most that doesn't count for one of them. If the index is damaged next, that is all there is to
   * go by for their files.
   */
  fun looked(dir: File, nowMs: Long, look: Look, rowsUncountedMs: Long, rowsSaved: Boolean) {
    if (nowMs < SavedRows.CLOCK_SET_MS) return
    val now = Look(nowMs, if (stuck || aside(dir).isFile) look.uncountedMs else rowsUncountedMs)
    unsaved = now
    if (!rowsSaved) return
    try {
      replace(File(dir, CLOCK), "$nowMs ${now.uncountedMs}")
      unsaved = null
    } catch (e: IOException) {
      Log.w(tag, "time of the last look not saved (${e.javaClass.simpleName})")
    }
  }

  /**
   * Deletes what isn't in [keep] or [busy], except sealed files that only miss their row because of a damaged index.
   * [uncountedMs] of their age, and of the old index's, doesn't count ([Look]).
   */
  fun sweep(dir: File, keep: Set<String>, nowMs: Long, uncountedMs: Long = 0L, busy: (String) -> Boolean = { false }) {
    fun tooOld(f: File): Boolean = nowMs - f.lastModified() - uncountedMs > keepMs
    val kept = aside(dir)
    if (kept.isFile && tooOld(kept)) kept.delete()
    val damagedAt = if (kept.isFile) kept.lastModified() else null
    dir.listFiles().orEmpty().forEach { f ->
      val index = f.name == NAME || f.name == CLOCK || f.name == kept.name || (stuck && f.name.startsWith(NAME))
      val rowLost = f.name.endsWith(sealed) && (stuck || (damagedAt != null && f.lastModified() <= damagedAt)) &&
          !tooOld(f)
      if (!index && f.name !in keep && !busy(f.name) && !rowLost) f.delete()
    }
  }

  /** A message was deleted by hand or collected: the index moved aside may name its sender. Its date still counts. */
  fun forgetText(dir: File) {
    val kept = aside(dir)
    if (!kept.isFile || kept.length() == 0L) return
    val at = kept.lastModified()
    try {
      kept.writeText("")
    } catch (e: IOException) {
      Log.w(tag, "${kept.name} couldn't be emptied (${e.javaClass.simpleName})")
    }
    kept.setLastModified(at)
  }

  /** Every file in the folder was deleted. */
  fun reset() {
    stuck = false
    unsaved = null
  }

  companion object {
    const val NAME = "index.json"
    /** "<clock at the last look> <uncounted>" */
    const val CLOCK = "clock"

    /** How far the clock moved since [lastMs] without being watched (it jumped, or the Portal was off), else 0. */
    fun jump(lastMs: Long?, nowMs: Long): Long = when {
      lastMs == null || nowMs < SavedRows.CLOCK_SET_MS -> 0L
      nowMs - lastMs in 0L..CallMessageLimits.LOOK_GAP_MS -> 0L
      else -> nowMs - lastMs
    }

    /** A row's date ([SavedRows.dated]) and what of its age doesn't count after [jumpMs]. A new date starts its age again. */
    fun aged(date: SavedRows.Dated, uncountedMs: Long, jumpMs: Long, nowMs: Long, keepMs: Long): Pair<SavedRows.Dated, Long> {
      val now = SavedRows.dated(date, nowMs, keepMs)
      if (now.atMs != date.atMs) return now to 0L
      return now to (uncountedMs + jumpMs).coerceIn(0L, (nowMs - now.atMs).coerceAtLeast(0L))
    }

    /** There is always the old file or the whole new one. Throws when that fails. */
    fun replace(file: File, text: String) {
      val temp = File(file.parentFile, file.name + ".tmp")
      try {
        FileOutputStream(temp).use { it.write(text.toByteArray()); it.fd.sync() }
        if (!temp.renameTo(file)) throw IOException("rename failed")
      } finally {
        temp.delete()
      }
    }
  }
}
