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
import java.util.zip.CRC32

/** The calendar addresses set up on this Portal. Not [complete] while the people here aren't read yet. */
internal class CalendarAddresses(addresses: List<String>, val complete: Boolean) {
  val addresses: Set<String> = addresses.filter { it.isNotBlank() }.map(CalendarFeed::normalizeUrl).toSet()
}

/**
 * The last good download of each calendar as one file, for a restart without internet: at most [MAX_FILES], each up to
 * [maxBytes], used for a day.
 *
 * A calendar is private and its address is the key to it. So a file is named by a hash of the address, neither the file
 * nor a [warn] line carries the address, the folder is the app's own cache (in no backup), and a file goes as soon as its
 * calendar is no longer [inUse]. A file is written beside its place, flushed and then renamed; a damaged one counts as
 * none. Its age needs the wall clock: with a clock that is wrong after a start, a file "from the future" isn't used.
 *
 * Blocking: not for the main thread. Nothing here throws; the worst case is no file.
 */
internal class CalendarFeedDisk(
    folder: () -> File,
    private val inUse: () -> CalendarAddresses,
    private val warn: (String) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val maxBytes: Int = MAX_BYTES,
    private val sync: (FileOutputStream) -> Unit = { it.fd.sync() },
) {
  private val dir by lazy(folder)
  /** Guards every change to [dir]; reads need none, as a rename replaces a file whole. */
  private val lock = Any()

  /** The last good download of [address], if it is less than a day old. */
  fun get(address: String): String? = read(File(dir, nameOf(address))) { input, header ->
    if (!isFresh(header.savedAtMs)) return@read null
    val bytes = ByteArray(header.length)
    input.readFully(bytes)
    if (checksum(bytes) != header.checksum) throw IOException("damaged")
    String(bytes, Charsets.UTF_8)
  }

  /**
   * Keeps [feed] as the last good download of [address]. One that is too large still ends the older one, and a calendar
   * that was removed during its download leaves nothing.
   */
  fun put(address: String, feed: String) = guarded("a calendar was not saved") {
    val name = nameOf(address)
    // No text has fewer bytes than characters, so a far too large one isn't even encoded.
    val bytes = if (feed.length > maxBytes) null else feed.toByteArray(Charsets.UTF_8).takeIf { it.size <= maxBytes }
    synchronized(lock) {
      if (name in inUse().names()) {
        val file = File(dir, name)
        if (bytes == null) remove(file)
        else {
          write(file, bytes)
          makeRoom(file)
        }
      }
    }
  }

  /** Removes what is a day old or damaged, and every file whose calendar isn't set up here any more. */
  fun tidy() = guarded("saved calendars were not tidied") {
    synchronized(lock) {
      val used = inUse()
      val names = used.names()
      files().forEach { file ->
        val savedAtMs = savedAt(file)
        // One from the future stays: the clock may be wrong only for the moment.
        val over = savedAtMs == null || nowMs() - savedAtMs >= MAX_AGE_MS
        if (over || (used.complete && file.name !in names)) remove(file)
      }
    }
  }

  // ---- files ----

  private class Header(val savedAtMs: Long, val length: Int, val checksum: Long)

  private fun CalendarAddresses.names(): Set<String> = addresses.map(::nameOf).toSet()

  private fun nameOf(address: String): String =
      MessageDigest.getInstance("SHA-256").digest(CalendarFeed.normalizeUrl(address).toByteArray(Charsets.UTF_8))
          .joinToString("") { "%02x".format(it) }

  private fun files(): List<File> = dir.listFiles().orEmpty().toList()

  private fun isFresh(savedAtMs: Long): Boolean = nowMs() - savedAtMs in 0 until MAX_AGE_MS

  private fun savedAt(file: File): Long? = read(file) { _, header -> header.savedAtMs }

  private fun checksum(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

  /** [take] gets the open file after its header; null when there is no file or it is damaged. */
  private fun <T : Any> read(file: File, take: (DataInputStream, Header) -> T?): T? =
      try {
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
          if (input.readInt() != FORMAT) throw IOException("damaged")
          val header = Header(input.readLong(), input.readInt(), input.readLong())
          if (header.length !in 0..maxBytes || input.available() != header.length) throw IOException("damaged")
          take(input, header)
        }
      } catch (missing: FileNotFoundException) {
        null
      } catch (e: IOException) {
        warn("a saved calendar was unreadable (${e.javaClass.simpleName})")
        null
      }

  /** Call with [lock] held. */
  private fun write(file: File, bytes: ByteArray) {
    val temporary = File(dir, file.name + TEMPORARY)
    try {
      if (!dir.isDirectory && !dir.mkdirs()) throw IOException("no folder")
      FileOutputStream(temporary).use { out ->
        DataOutputStream(BufferedOutputStream(out)).run {
          writeInt(FORMAT)
          writeLong(nowMs())
          writeInt(bytes.size)
          writeLong(checksum(bytes))
          write(bytes)
          flush()
        }
        sync(out)
      }
      if (!temporary.renameTo(file)) throw IOException("rename failed")
    } catch (e: IOException) {
      temporary.delete()
      throw e
    }
  }

  /** Removes the oldest beyond [MAX_FILES], those that can't be used first; never [keep]. With [lock] held. */
  private fun makeRoom(keep: File) {
    val others = files().filter { it != keep }
    if (others.size < MAX_FILES) return
    others.map { it to (savedAt(it)?.takeIf(::isFresh) ?: Long.MIN_VALUE) }
        .sortedByDescending { it.second }.drop(MAX_FILES - 1).forEach { remove(it.first) }
  }

  private fun remove(file: File) {
    if (!file.delete() && file.exists()) warn("a saved calendar could not be deleted")
  }

  /** A calendar that was read must still be shown when it can't be kept. */
  private fun guarded(problem: String, change: () -> Unit) {
    try {
      change()
    } catch (e: Exception) {
      warn("$problem (${e.javaClass.simpleName})")
    }
  }

  companion object {
    const val MAX_FILES = 4
    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    private const val FORMAT = 0x48434631 // "HCF1"
    private const val TEMPORARY = ".tmp"
  }
}
