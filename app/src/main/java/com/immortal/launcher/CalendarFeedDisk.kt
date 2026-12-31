/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.youtube.YtKeystoreSecureStore
import com.immortal.launcher.youtube.YtSecureStore
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** The calendar addresses set up on this Portal. Not [complete] while the people here aren't read yet. */
internal class CalendarAddresses(addresses: List<String>, val complete: Boolean) {
  val addresses: Set<String> = addresses.filter { it.isNotBlank() }.map(CalendarFeed::normalizeUrl).toSet()
}

/**
 * Tells whether two downloads of a calendar say the same. Without the DTSTAMP lines: Google puts the time of the download
 * into each of them, and nothing here reads them.
 */
internal data class CalendarFingerprint(val size: Int, val checksum: Long) {
  companion object {
    private val STAMP = "DTSTAMP".toByteArray(Charsets.US_ASCII)
    private const val LF: Byte = 10
    private const val CR: Byte = 13
    private const val SPACE: Byte = 32
    private const val TAB: Byte = 9
    private const val COLON: Byte = 58
    private const val SEMICOLON: Byte = 59

    fun of(calendar: ByteArray): CalendarFingerprint {
      val checksum = CRC32()
      var size = 0
      var stamp = false
      var start = 0
      while (start < calendar.size) {
        val end = nextLine(calendar, start)
        // A line that begins with a blank goes on with the one before.
        if (calendar[start] != SPACE && calendar[start] != TAB) stamp = isStamp(calendar, start)
        if (!stamp) {
          checksum.update(calendar, start, end - start)
          size += end - start
        }
        start = end
      }
      return CalendarFingerprint(size, checksum.value)
    }

    private fun nextLine(calendar: ByteArray, start: Int): Int {
      var at = start
      while (at < calendar.size && calendar[at] != LF && calendar[at] != CR) at++
      if (at + 1 < calendar.size && calendar[at] == CR && calendar[at + 1] == LF) at++
      return minOf(at + 1, calendar.size)
    }

    private fun isStamp(calendar: ByteArray, start: Int): Boolean {
      val after = start + STAMP.size
      if (after >= calendar.size || (calendar[after] != COLON && calendar[after] != SEMICOLON)) return false
      return STAMP.indices.all { calendar[start + it] == STAMP[it] }
    }
  }
}

/**
 * The last good download of each calendar as one file, for a restart without internet: at most [MAX_FILES], each of up to
 * [maxBytes] of calendar, used for a day.
 *
 * A calendar is private and its address is the key to it. So a file is sealed with a Keystore key ([storeOf], as the
 * people of Who's there?) and named by a hash of the address, no [warn] line carries anything of either, the folder is
 * the app's own cache (in no backup), and a file goes as soon as its calendar is no longer [inUse]. One that can never be
 * opened again is deleted; while only the Keystore doesn't answer, as after a power cut, it waits for the next read.
 *
 * Its age needs the wall clock: with a clock that is wrong after a start, a file "from the future" isn't used.
 *
 * Blocking: not for the main thread. Nothing here throws; the worst case is no file.
 */
internal class CalendarFeedDisk(
    folder: () -> File,
    private val inUse: () -> CalendarAddresses,
    private val warn: (String) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val maxBytes: Int = MAX_BYTES,
    private val storeOf: (File, sharing: () -> List<File>) -> YtSecureStore =
        { file, sharing -> YtKeystoreSecureStore(file, ALIAS, sharing) },
) {
  private val dir by lazy(folder)
  /** A calendar that doesn't compress at all still grows by a third as text, and a little for the rest. */
  private val maxFileBytes = maxBytes * 3L / 2 + 1024
  /** Guards [dir]: a file that can't be opened is deleted, which must not hit a newer one. */
  private val lock = Any()
  /** By file name: what this process last wrote. Guarded by [lock]. */
  private val written = HashMap<String, Written>()

  /** The last good download of [address], if it is less than a day old. */
  fun get(address: String): String? = synchronized(lock) {
    val file = fileOf(address)
    val text = try {
      // Before it is read whole. Nothing written here is that long.
      if (file.length() > maxFileBytes) throw SealedFileDamagedException("too long")
      store(file).load()
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt() // The reader was stopped while the key was waited for.
      null
    } catch (e: Exception) {
      warn("a saved calendar could not be opened (${e.javaClass.simpleName})")
      if (SealingKeys.isGone(e)) remove(file)
      null
    }
    try {
      text?.let(::unpack)
    } catch (e: Exception) {
      warn("a saved calendar was damaged (${e.javaClass.simpleName})")
      remove(file)
      null
    }
  }

  /**
   * Keeps [feed] as the last good download of [address]. One that is too large still ends the older one, and a calendar
   * that was removed during its download leaves nothing. The same calendar again isn't written for [REWRITE_MS]: its file
   * then counts from the first of these downloads, so it is given up earlier than it must be, never later.
   */
  fun put(address: String, feed: String) = guarded("a calendar was not saved") {
    // No text has fewer bytes than characters, so a far too large one isn't even encoded.
    val bytes = if (feed.length > maxBytes) null else feed.toByteArray(Charsets.UTF_8).takeIf { it.size <= maxBytes }
    synchronized(lock) {
      val file = fileOf(address)
      if (file.name in inUse().names()) {
        if (bytes == null) remove(file)
        else if (!isWritten(file, bytes)) {
          write(file, bytes)
          makeRoom(file)
        }
      }
    }
  }

  /** Removes what is a day old or not sealed, and every file whose calendar isn't set up here any more. */
  fun tidy() = guarded("saved calendars were not tidied") {
    synchronized(lock) {
      // Half-written ones, and those of the first version, which didn't seal.
      files().filterNot(::isSealed).forEach(::remove)
      val used = inUse()
      val names = used.names()
      files().forEach { file ->
        // One from the future stays: the clock may be wrong only for the moment.
        val over = nowMs() - file.lastModified() >= MAX_AGE_MS
        if (over || (used.complete && file.name !in names)) remove(file)
      }
    }
  }

  private class Written(val savedAtMs: Long, val content: CalendarFingerprint)

  // ---- files, all with [lock] held ----

  private fun CalendarAddresses.names(): Set<String> = addresses.map { fileOf(it).name }.toSet()

  private fun fileOf(address: String): File {
    val hash = MessageDigest.getInstance("SHA-256").digest(CalendarFeed.normalizeUrl(address).toByteArray(Charsets.UTF_8))
    return File(dir, hash.joinToString("") { "%02x".format(it) } + SUFFIX)
  }

  private fun files(): List<File> = dir.listFiles().orEmpty().toList()

  private fun isSealed(file: File): Boolean = file.name.endsWith(SUFFIX)

  private fun store(file: File): YtSecureStore = storeOf(file) { files().filter(::isSealed) }

  private fun isFresh(savedAtMs: Long): Boolean = nowMs() - savedAtMs in 0 until MAX_AGE_MS

  private fun isWritten(file: File, bytes: ByteArray): Boolean {
    val last = written[file.name] ?: return false
    return nowMs() - last.savedAtMs in 0 until REWRITE_MS && file.isFile && last.content == CalendarFingerprint.of(bytes)
  }

  private fun write(file: File, bytes: ByteArray) {
    val savedAtMs = nowMs()
    store(file).save(pack(savedAtMs, bytes))
    written[file.name] = Written(savedAtMs, CalendarFingerprint.of(bytes))
    // Only for [tidy] and [makeRoom], which open nothing; what [get] goes by is sealed inside.
    file.setLastModified(savedAtMs)
  }

  /** Removes the oldest beyond [MAX_FILES], those that can't be used first; never [keep]. */
  private fun makeRoom(keep: File) {
    val others = files().filter { isSealed(it) && it != keep }
    if (others.size < MAX_FILES) return
    others.map { it to (it.lastModified().takeIf(::isFresh) ?: Long.MIN_VALUE) }
        .sortedByDescending { it.second }.drop(MAX_FILES - 1).forEach { remove(it.first) }
  }

  private fun remove(file: File) {
    written.remove(file.name)
    if (!file.delete() && file.exists()) warn("a saved calendar could not be deleted")
  }

  // ---- what is sealed ----

  /** When it was saved, its size, and the calendar compressed: a tenth or so to seal, to write and to hold meanwhile. */
  private fun pack(savedAtMs: Long, bytes: ByteArray): String {
    val packed = ByteArrayOutputStream()
    GZIPOutputStream(packed).use { it.write(bytes) }
    return "$savedAtMs$SEPARATOR${bytes.size}$SEPARATOR${Base64.getEncoder().encodeToString(packed.toByteArray())}"
  }

  /** Null when it is too old, or from the future. Throws when it isn't what [pack] made. */
  private fun unpack(text: String): String? {
    val parts = text.split(SEPARATOR, limit = 3)
    val savedAtMs = parts[0].toLongOrNull()
    val size = parts.getOrNull(1)?.toIntOrNull()
    if (parts.size != 3 || savedAtMs == null || size == null || size !in 0..maxBytes) throw IOException("damaged")
    if (!isFresh(savedAtMs)) return null
    val bytes = ByteArray(size)
    DataInputStream(GZIPInputStream(Base64.getDecoder().decode(parts[2]).inputStream())).use { it.readFully(bytes) }
    return String(bytes, Charsets.UTF_8)
  }

  /** A calendar that was read must still be shown when it can't be kept. */
  private fun guarded(problem: String, change: () -> Unit) {
    try {
      change()
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
    } catch (e: Exception) {
      warn("$problem (${e.javaClass.simpleName})")
    }
  }

  companion object {
    const val MAX_FILES = 4
    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    const val REWRITE_MS = 6L * 60 * 60 * 1000
    /** Its own key: "Delete all" in Who's there? deletes that one. */
    private const val ALIAS = "hearthpane.calendar.saved"
    private const val SUFFIX = ".sealed"
    private const val SEPARATOR = '\n'
  }
}
