/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/** One saved download and when it was saved (epoch ms; 0 = unknown). */
internal data class HttpCacheEntry(val value: String, val savedAtMs: Long)

/** Where downloads were kept before they had a file each. */
internal interface HttpCacheOldStore {
  fun entries(): Map<String, HttpCacheEntry>

  /** Removes it for good; false when it is still there. */
  fun delete(): Boolean
}

/**
 * [HttpCache]'s downloads as one file each in [dir], so a save writes only its own file and nothing stays in memory.
 *
 * A file is named by a hash of its key: feed addresses can hold private tokens, so neither names nor [warn] lines carry
 * them. It is written beside its place, flushed and then renamed, so a crash or a full disk leaves the copy that was
 * there. Everything here may be lost at any time: that only means a new download.
 *
 * The first use moves the downloads out of [old], once. [old] is deleted only when every one has its file, so a crash or a
 * full disk midway means another try at the next start; a download that is newer by then stays. Blocking: not for the
 * main thread.
 */
internal class HttpCacheFiles(
    private val dir: File,
    private val old: HttpCacheOldStore,
    private val warn: (String) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val maxEntryBytes: Int = MAX_ENTRY_BYTES,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    private val sync: (FileOutputStream) -> Unit = { it.fd.sync() },
) {
  /** Guards every change to [dir]; reads need none, as a rename replaces a file whole. */
  private val lock = Any()
  @Volatile private var ready = false

  fun get(key: String): HttpCacheEntry? {
    prepare()
    return read(fileOf(key)) { input, savedAtMs, length ->
      val bytes = ByteArray(length)
      input.readFully(bytes)
      HttpCacheEntry(String(bytes, Charsets.UTF_8), savedAtMs)
    }
  }

  /** When [key] was saved, without reading its text; null when it isn't, or the time is unknown. */
  fun savedAt(key: String): Long? {
    prepare()
    return read(fileOf(key)) { _, savedAtMs, _ -> savedAtMs }?.takeIf { it > 0L }
  }

  /** False when it could not be saved (too large, disk full); the copy from before then stays. */
  fun put(key: String, value: String, savedAtMs: Long): Boolean {
    prepare()
    val bytes = value.toByteArray(Charsets.UTF_8)
    if (bytes.size > maxEntryBytes) {
      warn("a download of ${bytes.size / 1024} KB is too large to save")
      return false
    }
    return synchronized(lock) {
      val file = fileOf(key)
      write(file, bytes, savedAtMs).also { if (it) makeRoom(file) }
    }
  }

  // ---- files ----

  private fun fileOf(key: String): File {
    val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
    return File(dir, hash.joinToString("") { "%02x".format(it) } + SUFFIX)
  }

  /** [take] gets the open file after its header; null when there is no file or it is damaged. */
  private fun <T> read(file: File, take: (DataInputStream, Long, Int) -> T): T? =
      try {
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
          val format = input.readInt()
          val savedAtMs = input.readLong()
          val length = input.readInt()
          // The open file's own length: file.length() could already be that of a newer one.
          if (format != FORMAT || length < 0 || input.available() != length) throw IOException("damaged")
          take(input, savedAtMs, length)
        }
      } catch (missing: FileNotFoundException) {
        null
      } catch (e: IOException) {
        warn("a saved download was unreadable (${e.javaClass.simpleName})")
        null
      }

  /** Call with [lock] held. */
  private fun write(file: File, bytes: ByteArray, savedAtMs: Long): Boolean {
    val temporary = File(dir, file.name + TEMPORARY)
    return try {
      if (!dir.isDirectory && !dir.mkdirs()) throw IOException("no folder")
      FileOutputStream(temporary).use { out ->
        DataOutputStream(BufferedOutputStream(out)).run {
          writeInt(FORMAT)
          writeLong(savedAtMs)
          writeInt(bytes.size)
          write(bytes)
          flush()
        }
        sync(out)
      }
      if (!temporary.renameTo(file)) throw IOException("rename failed")
      true
    } catch (e: IOException) {
      temporary.delete()
      warn("a download was not saved (${e.javaClass.simpleName})")
      false
    }
  }

  /** Removes what nobody refreshed for [MAX_AGE_MS], then the oldest beyond the total; never [keep]. With [lock] held. */
  private fun makeRoom(keep: File) {
    val others = dir.listFiles().orEmpty().filter { it.name.endsWith(SUFFIX) && it != keep }
        .map { Triple(it, it.lastModified(), it.length()) }.sortedByDescending { it.second }
    val tooOld = nowMs() - MAX_AGE_MS
    var total = keep.length()
    others.forEach { (file, changedMs, length) ->
      total += length
      if ((changedMs < tooOld || total > maxTotalBytes) && file.delete()) total -= length
    }
  }

  // ---- the one-time move ----

  private fun prepare() {
    if (ready) return
    synchronized(lock) {
      if (ready) return
      dir.listFiles().orEmpty().filter { it.name.endsWith(TEMPORARY) }.forEach { it.delete() }
      if (!File(dir, MOVED).exists()) {
        try {
          moveOld()
        } catch (e: Exception) {
          warn("the old saved downloads could not be moved (${e.javaClass.simpleName})")
        }
      }
      ready = true
    }
  }

  private fun moveOld() {
    val entries = old.entries()
    val left = entries.count { (key, entry) -> !moved(key, entry) }
    if (left > 0) {
      warn("$left of ${entries.size} old saved downloads not moved; trying again at the next start")
      return
    }
    if (entries.isNotEmpty() && !old.delete()) {
      warn("the old saved downloads could not be deleted; trying again at the next start")
      return
    }
    if (!dir.isDirectory && !dir.mkdirs()) return // nothing was moved, so looking again costs nothing
    File(dir, MOVED).createNewFile()
  }

  private fun moved(key: String, entry: HttpCacheEntry): Boolean {
    val bytes = entry.value.toByteArray(Charsets.UTF_8)
    if (bytes.size > maxEntryBytes) return true // left behind: it is downloaded again
    val file = fileOf(key)
    val there = read(file) { _, savedAtMs, _ -> savedAtMs }
    return (there != null && there >= entry.savedAtMs) || write(file, bytes, entry.savedAtMs)
  }

  companion object {
    /** Far above any feed seen; it only stops a runaway answer. */
    const val MAX_ENTRY_BYTES = 4 * 1024 * 1024
    const val MAX_TOTAL_BYTES = 16L * 1024 * 1024
    /** A feed or coin list no longer used goes after this long. Team lists are refreshed weekly. */
    const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
    private const val FORMAT = 0x48504331 // "HPC1"
    private const val SUFFIX = ".bin"
    private const val TEMPORARY = ".tmp"
    private const val MOVED = "moved"
  }
}
