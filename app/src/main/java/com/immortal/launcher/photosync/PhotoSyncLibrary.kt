/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.photosync

import android.util.Log
import com.immortal.launcher.RemoteCompanionPhotoPolicy
import com.immortal.launcher.SavedFiles
import com.immortal.launcher.SavedRows
import com.immortal.launcher.photosync.PhotoSyncIndex.Entry
import com.immortal.launcher.photosync.PhotoSyncIndex.Index
import com.immortal.launcher.photosync.PhotoSyncIndex.Tombstone
import com.immortal.launcher.youtube.replaceWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * One Portal's shared album on disk: the photo files in [folder] plus this Portal's sync memory in
 * [stateFile] (first-seen times, a hash cache and the tombstones). Unit-tested on temp folders.
 * All methods are synchronized; the engine calls them from its one worker, and the peer
 * routes read [index] from server threads.
 *
 * A photo the owner deletes (it was here at the last scan and is gone now, and sync did not trash
 * it) becomes this Portal's tombstone, shared when "share deletions" was on at that moment.
 * Photos removed by a synced deletion go to [TRASH_DIR] inside the album and are purged after
 * [PhotoSyncIndex.TOMBSTONE_TTL_MS], never deleted outright.
 */
internal class PhotoSyncLibrary(
    val folder: File, private val stateFile: File, private val self: String,
    private val hashOf: (File) -> String = { file -> file.inputStream().use { sha256(it) } },
) {
  private data class Known(val hash: String, val name: String, val size: Long, val seen: Long)

  private var known = LinkedHashMap<String, Known>()          // hash -> what was here at the last scan
  private var hashCache = LinkedHashMap<String, String>()     // "name|size|mtime" -> hash
  private var tombstones: List<Tombstone> = emptyList()
  private var loaded = false
  /** What is in memory isn't in [stateFile] yet. */
  private var unsaved = false
  /** Received photos that are only in memory. */
  private var unsavedPhotos = 0
  /** When the record that was read had been written; null without one. */
  private var recordAtMs: Long? = null
  /** When the photos were first seen was lost with a damaged [stateFile]; until the next scan. */
  private var seenLost = false
  /** False until this process has scanned [folder] once: until then [index] would understate what is here. */
  @Volatile var scanned = false; private set

  @Synchronized fun index(): Index {
    load()
    return Index(known.values.map { Entry(it.hash, it.name, it.size, it.seen) }, tombstones)
  }

  /**
   * Re-reads [folder]. New files are hashed (once, then cached by name, size and mtime); files gone
   * since the last scan become tombstones (shared when [deletesShared]). Returns true when the
   * index changed.
   */
  @Synchronized fun scan(nowMs: Long, deletesShared: Boolean): Boolean {
    load()
    val previousKeys = known.keys.toSet()
    val previousCache = LinkedHashMap(hashCache)
    val files = photoFiles()
    val nextCache = LinkedHashMap<String, String>()
    val present = LinkedHashMap<String, Known>()
    val unreadable = HashSet<String>()
    val hashed = files.mapNotNull { file ->
      val cacheKey = "${file.name}|${file.length()}|${file.lastModified()}"
      val hash = hashCache[cacheKey] ?: runCatching { hashOf(file) }.getOrNull()
      if (hash == null) {
        unreadable += file.name
        return@mapNotNull null
      }
      nextCache[cacheKey] = hash
      file to hash
    }
    val clashCopies = clashCopiesOf(hashed)
    if (clashCopies.isNotEmpty()) moveToTrash(clashCopies, nowMs)
    for ((file, hash) in hashed) {
      if (file in clashCopies) continue
      if (hash in present) continue // the same photo twice under two names counts once
      present[hash] = Known(hash, file.name, file.length(), known[hash]?.seen ?: firstSeen(file, nowMs))
      if (present.size >= PhotoSyncIndex.MAX_ENTRIES) break
    }
    // Still here, only not readable just now: not deleted.
    known.values.filter { it.name in unreadable && it.hash !in present }.forEach { present[it.hash] = it }
    seenLost = false
    val deleted = previousKeys.filter { it !in present }
    val newTombs = deleted.map { Tombstone(it, nowMs, self, deletesShared) }
    known = present
    hashCache = nextCache
    // Our own new tombstones join as "mine" (shared or not), so a Portal never forgets what it
    // deleted; expired ones drop on every scan.
    val entries = known.values.map { Entry(it.hash, it.name, it.size, it.seen) }
    val merged = PhotoSyncIndex.mergeTombstones(Index(entries, tombstones + newTombs), emptyList(), nowMs)
    val changed = deleted.isNotEmpty() || present.keys != previousKeys || merged != tombstones
    tombstones = merged
    scanned = true
    purgeTrash(nowMs)
    if (changed || unsaved || nextCache != previousCache) save()
    return changed
  }

  /**
   * Taken for new, a photo from before the damage would outlive its deletion on another Portal. So would one that was
   * received just before the app ended, without its entry: that one is as old as its file, which is newer than the record.
   */
  private fun firstSeen(file: File, nowMs: Long): Long {
    val fileAtMs = file.lastModified()
    if (seenLost) return fileAtMs.coerceIn(0L, nowMs)
    val sinceMs = recordAtMs.takeUnless { scanned } ?: return nowMs
    return if (fileAtMs in sinceMs - FILE_TIME_SLACK_MS..nowMs) fileAtMs else nowMs
  }

  /** Keeps other Portals' shared deletions (so they travel on) after an exchange. */
  @Synchronized fun mergeReceived(received: List<Tombstone>, nowMs: Long) {
    load()
    val merged = PhotoSyncIndex.mergeTombstones(index(), received, nowMs)
    if (merged != tombstones) { tombstones = merged; save() }
  }

  /** True when a photo with [hash] is held here. */
  @Synchronized fun holds(hash: String): Boolean { load(); return hash in known }

  /** The file holding [hash], for serving it to a peer; null when it is not (or no longer) here. */
  @Synchronized fun fileFor(hash: String): File? {
    load()
    val k = known[hash] ?: return null
    return File(folder, k.name).takeIf { it.isFile && it.length() == k.size }
  }

  /**
   * Runs [receive], during which [noteStored] writes the record only now and then, and writes the rest however it ends.
   * Should the app die meanwhile, the next scan finds the photos themselves and hashes them again.
   */
  fun <T> receiving(receive: () -> T): T = try {
    receive()
  } finally {
    saveReceived()
  }

  @Synchronized private fun saveReceived() { if (unsavedPhotos > 0) save() }

  /**
   * Records a photo sync just stored as [name], so the next scan does not hash it again. Only within [receiving]: the
   * whole record is written for it, so not for each photo.
   */
  @Synchronized fun noteStored(hash: String, name: String, nowMs: Long) {
    load()
    val file = File(folder, name)
    if (!file.isFile) return
    known[hash] = Known(hash, name, file.length(), nowMs)
    hashCache["$name|${file.length()}|${file.lastModified()}"] = hash
    unsaved = true
    if (++unsavedPhotos >= SAVE_EVERY) save()
  }

  /**
   * Moves the local copies of [hashes] to the album's trash (a synced deletion). They leave the
   * index without becoming this Portal's own tombstones; the received tombstones already cover them.
   * Returns how many files moved.
   */
  @Synchronized fun trash(hashes: Collection<String>, nowMs: Long): Int {
    load()
    val bin = File(folder, TRASH_DIR).apply { mkdirs() }
    var moved = 0
    for (hash in hashes) {
      val k = known[hash] ?: continue
      val file = File(folder, k.name)
      if (file.isFile && file.renameTo(File(bin, "$nowMs-${k.name}"))) { known.remove(hash); moved++ }
    }
    if (moved > 0) save()
    return moved
  }

  /** True when [name] is taken in the album by any file (the caller picks a free one). */
  @Synchronized fun nameTaken(name: String): Boolean = File(folder, name).exists()

  /**
   * Files named like a clash copy ("beach (2).jpg") holding exactly the bytes of their base file
   * ("beach.jpg") in the album: a duplicate that adds nothing. They move to the trash (recoverable).
   */
  private fun clashCopiesOf(hashed: List<Pair<File, String>>): Set<File> {
    val byName = hashed.associate { (f, h) -> f.name to h }
    return hashed.filter { (f, h) ->
      val m = CLASH_COPY.matchEntire(f.name) ?: return@filter false
      byName[m.groupValues[1] + m.groupValues[3]] == h
    }.mapTo(HashSet()) { it.first }
  }

  private fun moveToTrash(files: Collection<File>, nowMs: Long) {
    val bin = File(folder, TRASH_DIR).apply { mkdirs() }
    files.forEach { it.renameTo(File(bin, "$nowMs-${it.name}")) }
  }

  // ---- Disk ------------------------------------------------------------------------------------

  private fun photoFiles(): List<File> =
      (folder.listFiles() ?: emptyArray()).filter {
        it.isFile && !it.name.startsWith(".") && RemoteCompanionPhotoPolicy.validName(it.name) &&
            it.length() in 1..RemoteCompanionPhotoPolicy.MAX_BYTES.toLong()
      }.sortedBy { it.name }

  private fun purgeTrash(nowMs: Long) {
    val bin = File(folder, TRASH_DIR)
    (bin.listFiles() ?: return).forEach { f ->
      val at = f.name.substringBefore('-').toLongOrNull() ?: f.lastModified()
      if (nowMs - at > PhotoSyncIndex.TOMBSTONE_TTL_MS) f.delete()
    }
  }

  /**
   * Once per process. While the file is there but can't be read it throws, so nothing is saved over it: without the
   * tombstones, photos deleted here come back from the other Portals. A damaged one is kept aside, and gives what it can.
   */
  private fun load() {
    if (loaded) return
    val raw = try {
      if (stateFile.exists()) stateFile.readText() else null
    } catch (e: IOException) {
      throw IOException("the album's record can't be read now (${e.javaClass.simpleName})")
    }
    loaded = true
    if (raw == null) return
    recordAtMs = stateFile.lastModified().takeIf { it > 0L }
    if (raw.isBlank()) { // cut off before a byte was written
      seenLost = true
      unsaved = true
      return
    }
    val state = SavedRows.readMembers(raw) { it }
    val parts = state.rows.toMap()
    var damaged = state.damaged
    fun rows(part: String): List<JSONArray> {
      val saved = parts[part] as? JSONArray
      val rows = saved?.let { a -> (0 until a.length()).mapNotNull { a.optJSONArray(it) } }.orEmpty()
      if (saved == null || rows.size < saved.length()) damaged = true
      return rows
    }
    rows("known").forEach { r ->
      val hash = r.optString(0)
      if (PhotoSyncIndex.validHash(hash)) known[hash] = Known(hash, r.optString(1), r.optLong(2), r.optLong(3)) else damaged = true
    }
    (parts["cache"] as? JSONObject)?.let { c ->
      c.keys().forEach { k -> c.optString(k).takeIf(PhotoSyncIndex::validHash)?.let { hashCache[k] = it } }
    }
    seenLost = damaged
    val tombs = rows("tombs")
    tombstones = tombs.mapNotNull(::tombstone)
    if (damaged || tombstones.size < tombs.size) {
      SavedFiles.keepDamaged(stateFile, TAG)
      unsaved = true
    }
  }

  private fun tombstone(row: JSONArray): Tombstone? =
      PhotoSyncIndex.decode(JSONObject().put("e", JSONArray()).put("x", JSONArray().put(row)))?.tombstones?.singleOrNull()

  /** The old file stays when this fails; the next scan tries again. */
  private fun save() {
    unsavedPhotos = 0 // also when it fails: tried again with the next ones, and by the next scan
    val json = JSONObject()
        // First: of a file that breaks off, what stands before the break still counts.
        .put("tombs", PhotoSyncIndex.encode(Index(emptyList(), tombstones)).getJSONArray("x"))
        .put("known", JSONArray().apply { known.values.forEach { put(JSONArray().put(it.hash).put(it.name).put(it.size).put(it.seen)) } })
        .put("cache", JSONObject().apply { hashCache.forEach { (k, v) -> put(k, v) } })
    unsaved = try {
      stateFile.replaceWith(json.toString().toByteArray())
      false
    } catch (e: IOException) {
      Log.w(TAG, "the album's record is not saved (${e.javaClass.simpleName})")
      true
    }
  }

  companion object {
    private const val TAG = "HearthpanePhotoSync"
    const val TRASH_DIR = ".photosync-trash"
    const val SAVE_EVERY = 20
    /** Some file systems keep whole or even seconds only. */
    private const val FILE_TIME_SLACK_MS = 2_000L
    private val CLASH_COPY = Regex("^(.*) \\((\\d{1,3})\\)(\\.[A-Za-z0-9]+)$")
    fun sha256(input: InputStream): String {
      val md = MessageDigest.getInstance("SHA-256")
      val buf = ByteArray(64 * 1024)
      while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
      return md.digest().joinToString("") { "%02x".format(it) }
    }
  }
}
