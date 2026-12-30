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
 * [PhotoSyncIndex.TOMBSTONE_TTL_MS] with the Portal on, whatever the clock says, never deleted outright.
 */
internal class PhotoSyncLibrary(
    val folder: File, private val stateFile: File, private val self: String,
    private val hashOf: (File) -> String = { file -> file.inputStream().use { sha256(it) } },
) {
  private data class Known(val hash: String, val name: String, val size: Long, val seen: Long,
      /** What [seen] was before a clock that is behind lowered it; until the clock is past it, [seen] is provisional. */
      val laterMs: Long? = null)

  private var known = LinkedHashMap<String, Known>()          // hash -> what was here at the last scan
  private var hashCache = LinkedHashMap<String, String>()     // "name|size|mtime" -> hash
  private var tombstones: List<Tombstone> = emptyList()
  private var loaded = false
  /** What is in memory isn't in [stateFile] yet. */
  private var unsaved = false
  /** Received photos that are only in memory. */
  private var unsavedPhotos = 0
  /** At the last scan; null before the first. */
  private var clock: PhotoSyncClock? = null
  /** [PhotoSyncClock.watchedMs] in [stateFile]. */
  private var savedWatchedMs = 0L
  /** What is in the trash, by its name there -> [PhotoSyncClock.watchedMs] when it came. */
  private val trashedAt = HashMap<String, Long>()
  /** False until this process has scanned [folder] once: until then [index] would understate what is here. */
  @Volatile var scanned = false; private set

  @Synchronized fun index(): Index {
    load()
    return Index(known.values.map { Entry(it.hash, it.name, it.size, it.seen) }, tombstones)
  }

  /**
   * Re-reads [folder]. New files are hashed (once, then cached by name, size and mtime); files gone
   * since the last scan become tombstones (shared when [deletesShared], but never when too many are gone
   * at once). Returns true when the index changed. Throws when [folder] can't be listed; nothing changes then.
   * [steadyMs] is the time since the Portal was switched on, which tells when the clock itself was set.
   */
  @Synchronized fun scan(nowMs: Long, deletesShared: Boolean, steadyMs: Long = nowMs): Boolean {
    load()
    val previousKeys = known.keys.toSet()
    val previousCache = LinkedHashMap(hashCache)
    val files = photoFiles()
    followClock(nowMs, steadyMs)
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
      val before = known[hash]
      present[hash] = Known(hash, file.name, file.length(), before?.seen ?: nowMs, before?.laterMs)
    }
    // Still here, only not readable just now: not deleted.
    known.values.filter { it.name in unreadable && it.hash !in present }.forEach { present[it.hash] = it }
    val deleted = previousKeys.filter { it !in present }
    // Not one whose file is still there, though it can't be read or has other bytes now.
    // Nor one that sync moved to the trash, when the app ended before that was saved.
    val moved = if (deleted.isEmpty()) emptySet() else movedUnsaved()
    val gone = deleted.map { known.getValue(it) }
        .filter { !File(folder, it.name).exists() && (it.name to it.size) !in moved }.map { it.hash }
    val tooMany = PhotoSyncIndex.tooManyAtOnce(gone.size, previousKeys.size)
    if (tooMany && deletesShared) {
      android.util.Log.w("HearthpanePhotoSync", "${gone.size} of ${previousKeys.size} photos gone at once: not deleted elsewhere")
    }
    val newTombs = gone.map { Tombstone(it, nowMs, self, deletesShared && !tooMany) }
    known = present
    hashCache = nextCache
    // Our own new tombstones join as "mine" (shared or not), so a Portal never forgets what it
    // deleted; expired ones drop on every scan.
    val entries = known.values.map { Entry(it.hash, it.name, it.size, it.seen) }
    val merged = PhotoSyncIndex.mergeTombstones(Index(entries, tombstones + newTombs), emptyList(), nowMs)
    val changed = deleted.isNotEmpty() || present.keys != previousKeys || merged != tombstones
    tombstones = merged
    scanned = true
    purgeTrash()
    if (changed || unsaved || nextCache != previousCache) save()
    return changed
  }

  /**
   * A photo that came while the clock was behind would be older than a deletion from before it came, and go. So once the
   * clock is set, all that got a time since the Portal was switched on count as new, as do those from the future. The
   * latter only for now: maybe this clock is behind, so they count as new again at each start and change of the clock, and
   * a last time when it has reached what they had.
   *
   * A deletion from the future would take photos added later: one made here is only remembered, others are dropped.
   */
  private fun followClock(nowMs: Long, steadyMs: Long) {
    val last = clock
    val next = last?.next(nowMs, steadyMs) ?: PhotoSyncClock.first(nowMs, steadyMs)
    val wrongSince = last?.wrongSince(next)
    clock = next
    val restarted = last == null || next.steadyMs < last.steadyMs
    if (restarted || wrongSince != null || next.watchedMs - savedWatchedMs >= SAVE_WATCHED_MS) unsaved = true
    val wrong = known.values.filter { k ->
      k.seen > nowMs || (wrongSince != null && k.seen >= wrongSince) ||
          (k.laterMs != null && (restarted || wrongSince != null || k.laterMs <= nowMs))
    }
    wrong.forEach { known[it.hash] = it.copy(seen = nowMs, laterMs = maxOf(it.seen, it.laterMs ?: 0L).takeIf { at -> at > nowMs }) }
    val (right, ahead) = tombstones.partition { it.at <= nowMs + PhotoSyncClock.JUMP_MS }
    tombstones = right + ahead.filter { it.by == self }.map { it.copy(at = nowMs, shared = false) }
    if (wrong.isNotEmpty() || ahead.isNotEmpty()) unsaved = true
  }

  /** Keeps other Portals' shared deletions (so they travel on) after an exchange. */
  @Synchronized fun mergeReceived(received: List<Tombstone>, nowMs: Long) {
    load()
    val merged = PhotoSyncIndex.mergeTombstones(index(), received, nowMs)
    if (merged != tombstones) { tombstones = merged; save() }
  }

  /** True when a photo with [hash] is held here. */
  @Synchronized fun holds(hash: String): Boolean { load(); return hash in known }

  /** True when each of [wanted] is held here: an exchange that asked for them did all it could. */
  fun arrived(wanted: List<Entry>): Boolean = wanted.all { holds(it.hash) }

  /** The file holding [hash], for serving it to a peer; null when it is not (or no longer) here. */
  @Synchronized fun fileFor(hash: String): File? {
    load()
    val k = known[hash] ?: return null
    return File(folder, k.name).takeIf { it.isFile && it.length() == k.size }
  }

  /**
   * Runs [receive], during which [noteStored] writes the record only now and then, and writes the rest however it ends.
   * Should the app die meanwhile, the next scan finds the photos themselves, hashes them again and takes them for new.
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
      if (file.isFile && toBin(file, bin, nowMs)) { known.remove(hash); moved++ }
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
    files.forEach { toBin(it, bin, nowMs) }
  }

  /**
   * Name and size of what is in the trash and not in the record. What the record has there it doesn't have in the album,
   * unless it was added again, and then the owner may delete it.
   */
  private fun movedUnsaved(): Set<Pair<String, Long>> =
      File(folder, TRASH_DIR).listFiles().orEmpty().filter { it.name !in trashedAt }
          .mapTo(HashSet()) { it.name.substringAfter('-') to it.length() }

  private fun toBin(file: File, bin: File, nowMs: Long): Boolean {
    val name = "$nowMs-${file.name}"
    if (!file.renameTo(File(bin, name))) return false
    trashedAt[name] = clock?.watchedMs ?: 0L
    return true
  }

  // ---- Disk ------------------------------------------------------------------------------------

  private fun photoFiles(): List<File> =
      // Null: no storage or no permission just now. That says nothing about the photos.
      (folder.listFiles() ?: throw java.io.IOException("the album can't be read now")).filter {
        it.isFile && !it.name.startsWith(".") && RemoteCompanionPhotoPolicy.validName(it.name) &&
            it.length() in 1..RemoteCompanionPhotoPolicy.MAX_BYTES.toLong()
      }.sortedBy { it.name }

  /** One that isn't known yet (of an older version) counts from now on, as when the count itself was lost. */
  private fun purgeTrash() {
    val files = File(folder, TRASH_DIR).listFiles() ?: return
    val watchedMs = clock?.watchedMs ?: return
    for (f in files) {
      val since = trashedAt[f.name]
      if (since == null || since > watchedMs) {
        trashedAt[f.name] = watchedMs
        unsaved = true
      } else if (watchedMs - since > PhotoSyncIndex.TOMBSTONE_TTL_MS && f.delete()) {
        trashedAt.remove(f.name)
        unsaved = true
      }
    }
    trashedAt.keys.retainAll(files.mapTo(HashSet()) { it.name })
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
    if (raw.isBlank()) { // cut off before a byte was written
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
      if (PhotoSyncIndex.validHash(hash)) {
        known[hash] = Known(hash, r.optString(1), r.optLong(2), r.optLong(3), r.optLong(4).takeIf { it > 0L })
      } else damaged = true
    }
    (parts["clock"] as? JSONArray)?.takeIf { it.length() == 3 }?.let { c ->
      clock = PhotoSyncClock(c.optLong(0), c.optLong(1), c.optLong(2))
      savedWatchedMs = c.optLong(2)
    }
    (parts["trash"] as? JSONObject)?.let { t -> t.keys().forEach { trashedAt[it] = t.optLong(it) } }
    (parts["cache"] as? JSONObject)?.let { c ->
      c.keys().forEach { k -> c.optString(k).takeIf(PhotoSyncIndex::validHash)?.let { hashCache[k] = it } }
    }
    val tombs = rows("tombs")
    tombstones = tombs.mapNotNull(::tombstone)
    if (!PhotoSyncIndex.judged(parts[PhotoSyncIndex.MARK])) { // of an older version, or broken off
      tombstones = PhotoSyncIndex.notShared(tombstones)
      unsaved = true
    }
    if (damaged || tombstones.size < tombs.size) {
      SavedFiles.keepDamaged(stateFile, TAG)
      unsaved = true
    }
  }

  private fun tombstone(row: JSONArray): Tombstone? =
      PhotoSyncIndex.decode(JSONObject().put("e", JSONArray()).put("x", JSONArray().put(row)))?.tombstones?.singleOrNull()

  private fun row(k: Known): JSONArray =
      JSONArray().put(k.hash).put(k.name).put(k.size).put(k.seen).apply { k.laterMs?.let { put(it) } }

  /** The old file stays when this fails; the next scan tries again. */
  private fun save() {
    unsavedPhotos = 0 // also when it fails: tried again with the next ones, and by the next scan
    val json = JSONObject()
        // First: of a file that breaks off, what stands before the break still counts.
        .put("tombs", PhotoSyncIndex.encode(Index(emptyList(), tombstones)).getJSONArray("x"))
        .put("known", JSONArray().apply { known.values.forEach { put(row(it)) } })
        .put(PhotoSyncIndex.MARK, PhotoSyncIndex.JUDGED)
        .put("trash", JSONObject().apply { trashedAt.forEach { (name, atMs) -> put(name, atMs) } })
        .put("cache", JSONObject().apply { hashCache.forEach { (k, v) -> put(k, v) } })
    clock?.let { json.put("clock", JSONArray().put(it.bootMs).put(it.steadyMs).put(it.watchedMs)) }
    unsaved = try {
      stateFile.replaceWith(json.toString().toByteArray())
      savedWatchedMs = clock?.watchedMs ?: 0L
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
    /** Lost with the app, that much only keeps the trash longer. */
    private const val SAVE_WATCHED_MS = 60 * 60_000L
    private val CLASH_COPY = Regex("^(.*) \\((\\d{1,3})\\)(\\.[A-Za-z0-9]+)$")
    fun sha256(input: InputStream): String {
      val md = MessageDigest.getInstance("SHA-256")
      val buf = ByteArray(64 * 1024)
      while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
      return md.digest().joinToString("") { "%02x".format(it) }
    }
  }
}
