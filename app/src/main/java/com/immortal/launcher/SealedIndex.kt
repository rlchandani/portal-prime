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
 * The index of a folder of sealed files (video messages). A sealed file doesn't say whose it is, so without its row it
 * can't be shown, but an index that can't be read must never delete it. The damaged index is moved aside
 * ([SavedFiles.aside]); while it is there, sealed files from before it without a row stay until they are [keepMs] old by
 * their own date. The index moved aside goes after [keepMs] too, when none of them is left.
 */
internal class SealedIndex(private val sealed: String, private val keepMs: Long, private val tag: String) {
  /** The index can't be read and couldn't be moved aside: nothing without a row is deleted, nothing written over it. */
  @Volatile private var stuck = false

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

  /** Deletes what isn't in [keep] or [busy], except sealed files that only miss their row because of a damaged index. */
  fun sweep(dir: File, keep: Set<String>, nowMs: Long, busy: (String) -> Boolean = { false }) {
    val kept = aside(dir)
    if (kept.isFile && nowMs - kept.lastModified() > keepMs) kept.delete()
    val damagedAt = if (kept.isFile) kept.lastModified() else null
    dir.listFiles().orEmpty().forEach { f ->
      val index = f.name == NAME || f.name == kept.name || (stuck && f.name.startsWith(NAME))
      val rowLost = f.name.endsWith(sealed) && (stuck || (damagedAt != null && f.lastModified() <= damagedAt)) &&
          nowMs - f.lastModified() <= keepMs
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
  fun reset() { stuck = false }

  companion object {
    const val NAME = "index.json"
  }
}
