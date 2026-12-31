/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

/**
 * Video messages received by this Portal, plus its own copies of the ones it sent: sealed files under
 * `no_backup/hearthpane_vmsg` (blocked for the fleet file routes, excluded from backups), plus a
 * metadata index. Files are re-sealed at rest under the Keystore-wrapped data key as the upload
 * streams in; nothing is ever decrypted to disk. Also owns the sender's temp directory, which must
 * be empty whenever no message is being composed.
 */
internal object CallMessageStore {
  private const val TAG = "HearthpaneCallMsg"
  const val DIR = "hearthpane_vmsg"
  const val OUT_DIR = "hearthpane_vmsg_out"
  private const val INDEX = SealedIndex.NAME
  private const val SEALED = ".hpv"
  private const val PART = ".part"
  private const val PRUNE_EVERY_MS = 6 * 60 * 60_000L

  private val lock = Any()
  private val index = SealedIndex(SEALED, CallMessageLimits.KEEP_MS, TAG)
  private val inflight = HashSet<String>()
  /** The index on disk is behind [messages]: writing it failed. Under [lock]. */
  private var unwritten = false
  /** Once per open player. Not under [lock], which a finishing upload may hold while the main thread opens one. */
  private val playing = CopyOnWriteArrayList<String>()
  private val mutable = MutableStateFlow<List<CallMessage>>(emptyList())
  val messages: StateFlow<List<CallMessage>> = mutable.asStateFlow()
  @Volatile private var app: Context? = null

  fun dir(c: Context): File = File(c.noBackupFilesDir, DIR).apply { mkdirs() }
  fun outDir(c: Context): File = File(c.noBackupFilesDir, OUT_DIR).apply { mkdirs() }
  fun file(c: Context, id: String): File? = if (CallMessageList.isId(id)) File(dir(c), id + SEALED) else null

  /** Loads once per process, prunes, removes leftovers, and keeps pruning every few hours. */
  fun ensureLoaded(context: Context) {
    if (app != null) return
    synchronized(lock) {
      if (app != null) return
      val c = context.applicationContext
      mutable.value = index.load(dir(c), { String(AtomicFile(File(dir(c), INDEX)).readFully()) }, CallMessageList::read)
          .distinctBy { it.id }
      app = c
      pruneLocked(c)
      sweepOutgoing(c)
    }
    runCatching { CallPhoneOutbox.prune(context) }
    // On a worker: it writes and syncs. The stores' own locks keep it apart from a save or a delete.
    val c = context.applicationContext
    CallMessageUpkeep.start(CoroutineScope(SupervisorJob() + Dispatchers.IO), PRUNE_EVERY_MS,
        { Log.w(TAG, "messages not cleaned up: ${it.javaClass.simpleName}") }, { prune(c) }, { CallPhoneOutbox.prune(c) })
  }

  fun prune(context: Context, nowMs: Long = Calling.now()) = synchronized(lock) { pruneLocked(context.applicationContext, nowMs) }

  /** For composables: the first load reads, prunes and sweeps on disk, so it runs on [io]. */
  suspend fun ensureLoadedOffMain(context: Context, prune: Boolean = false, io: CoroutineDispatcher = Dispatchers.IO) =
      withContext(io) { ensureLoaded(context); if (prune) prune(context) }

  /**
   * Streams one verified upload into the store. [copyBody] copies the HTTP body into the given
   * stream. Returns null on success, a refusal, or throws when the body fails authentication (the
   * partial file is deleted either way). In a full mailbox the oldest watched message makes room
   * ([CallMessageList.makeRoom]), but only once the new one is stored: a failed upload costs nothing.
   */
  fun receive(context: Context, v: CallMessageWire.Verified, on: Boolean, now: Long, copyBody: (OutputStream) -> Long): CallMessageRefusal? {
    ensureLoaded(context)
    val c = context.applicationContext
    val put = v.put
    val plain = CallMessageCrypto.plainLength(put.sealedBytes)
    synchronized(lock) {
      CallMessageList.canAccept(mutable.value, put.id, plain, put.durationMs, dir(c).usableSpace, on, v.from,
          playing.toSet(), now)?.let { return it }
      // One upload at a time: the agent has four HTTP threads that calls and phones also need.
      if (inflight.isNotEmpty()) return CallMessageRefusal.BUSY
      inflight.add(put.id)
    }
    val part = File(dir(c), put.id + PART)
    try {
      val restKey = CallMessageCrypto.restKey(CallMessageKeys.dataKeyForNew(dir(c)), put.id)
      val transit = CallMessageCrypto.transitKey(requireNotNull(HouseholdKey.get(c)), put.id)
      FileOutputStream(part).use { fos ->
        val out = BufferedOutputStream(fos, CallMessageCrypto.SEALED_CHUNK)
        val opener = CallMessageCrypto.Opener(transit, put.id, put.sealedBytes) { i, final, bytes, len ->
          out.write(CallMessageCrypto.sealChunk(restKey, put.id, i, final, bytes, len))
        }
        copyBody(Deadline(opener, System.currentTimeMillis() + CallMessageLimits.UPLOAD_DEADLINE_MS))
        opener.finish()
        out.flush()
        fos.fd.sync()
      }
      val sealed = File(dir(c), put.id + SEALED)
      synchronized(lock) {
        // Under the lock, with its row: a prune in between would take it for a leftover.
        if (!part.renameTo(sealed)) throw java.io.IOException("rename failed")
        // Asked again: the one that was to go may have been opened during the upload.
        val leaving = CallMessageList.makeRoom(mutable.value, v.from, playing.toSet(), now)
            ?: run { sealed.delete(); return CallMessageRefusal.FULL }
        val stored = CallMessage(put.id, v.from, put.fromName, now, put.durationMs, sealed.length(), put.audioOnly, callId = put.callId)
        val look = index.look(dir(c), now)
        if (!commit(c, CallMessageList.add(mutable.value.filterNot { it.id in leaving }, stored, now, look.lastMs), now, look)) {
          sealed.delete()
          throw java.io.IOException("message index not saved") // the sender still has it, and is told
        }
        leaving.forEach { CallMessagePosters.forget(it) }
      }
      Log.i(TAG, "message ${put.id.take(4)}… stored (${sealed.length() / 1024} KiB)")
      return null
    } finally {
      part.delete()
      synchronized(lock) { inflight.remove(put.id) }
    }
  }

  /**
   * After the recipient confirmed [id], keeps this Portal's own copy of the message it sent, sealed
   * at rest under this Portal's data key exactly like a received one (Recent plays it back). Reads
   * the take through [input] (opened before the upload, so it still works if the take was unlinked).
   * Best effort: a sent copy that can't be kept never fails the send.
   */
  fun keepSent(context: Context, input: java.io.InputStream, plainBytes: Long, id: String, to: CallPeer, durationMs: Long,
               audioOnly: Boolean, callId: String?, now: Long): Boolean {
    ensureLoaded(context)
    val c = context.applicationContext
    if (!CallMessageList.isId(id) || plainBytes <= 0 || plainBytes > CallMessageLimits.MAX_BYTES) return false
    val name = DinnerWire.cleanName(to.name) ?: return false
    if (!DinnerWire.isDeviceId(to.id)) return false
    synchronized(lock) {
      if (mutable.value.any { it.id == id } || id in inflight) return false
      if (dir(c).usableSpace - plainBytes < CallMessageLimits.MIN_FREE_BYTES) { Log.i(TAG, "sent copy skipped: low space"); return false }
      inflight.add(id)
    }
    val part = File(dir(c), id + PART)
    return try {
      val restKey = CallMessageCrypto.restKey(CallMessageKeys.dataKeyForNew(dir(c)), id)
      FileOutputStream(part).use { fos ->
        val out = BufferedOutputStream(fos, CallMessageCrypto.SEALED_CHUNK)
        CallMessageCrypto.seal(restKey, id, java.io.BufferedInputStream(input, CallMessageLimits.CHUNK), plainBytes, out)
        out.flush()
        fos.fd.sync()
      }
      val sealed = File(dir(c), id + SEALED)
      synchronized(lock) {
        if (!part.renameTo(sealed)) throw java.io.IOException("rename failed")
        val copy = CallMessage(id, to.id, name, now, durationMs, sealed.length(), audioOnly,
            seen = true, outgoing = true, callId = callId?.takeIf(CallWire::isCallId))
        val look = index.look(dir(c), now)
        if (!commit(c, CallMessageList.add(mutable.value, copy, now, look.lastMs), now, look)) {
          sealed.delete()
          throw java.io.IOException("message index not saved")
        }
      }
      Log.i(TAG, "sent copy ${id.take(4)}… kept (${sealed.length() / 1024} KiB)")
      true
    } catch (e: Exception) {
      Log.w(TAG, "sent copy not kept: ${e.javaClass.simpleName}")
      false
    } finally {
      part.delete()
      synchronized(lock) { inflight.remove(id) }
    }
  }

  /** While a message is open in the player it never makes room for a new one. Each call needs one [closePlaying]. */
  fun openPlaying(id: String) { playing.add(id) }
  fun closePlaying(id: String) { playing.remove(id) }

  fun markSeen(context: Context, id: String) = synchronized(lock) {
    val next = CallMessageList.markSeen(mutable.value, id)
    if (next != mutable.value) save(context.applicationContext, next)
  }

  fun delete(context: Context, id: String) = synchronized(lock) {
    val c = context.applicationContext
    file(c, id)?.delete()
    CallMessagePosters.forget(id)
    index.forgetText(dir(c))
    save(c, mutable.value.filterNot { it.id == id })
  }

  /** Settings › Calls › Delete all messages: every file, the index, and the at-rest key. */
  fun deleteAll(context: Context) = synchronized(lock) {
    val c = context.applicationContext
    dir(c).listFiles()?.forEach { it.delete() }
    index.reset()
    CallMessageKeys.forget(dir(c))
    CallMessagePosters.forgetAll()
    save(c, emptyList())
  }

  /**
   * [deleteAll] for a button that was armed while [shown] were the messages here. Nothing is gone when the list is another
   * one now or a message is just coming in: nobody agreed to delete that one.
   */
  fun deleteAllShown(context: Context, shown: Set<String>): DeleteAllResult = synchronized(lock) {
    if (inflight.isNotEmpty()) return DeleteAllResult.ARRIVING
    if (mutable.value.mapTo(HashSet()) { it.id } != shown) return DeleteAllResult.CHANGED
    deleteAll(context)
    DeleteAllResult.DONE
  }

  fun bytesUsed(context: Context): Long = dir(context).listFiles()?.filter { it.name.endsWith(SEALED) }?.sumOf { it.length() } ?: 0L

  /** No message is being composed when this runs: any sender temp file is a leftover. */
  fun sweepOutgoing(context: Context) {
    outDir(context).listFiles()?.forEach { f -> if (f.delete()) Log.i(TAG, "removed a leftover outgoing file") }
  }

  fun outgoingCount(context: Context): Int = outDir(context).listFiles()?.size ?: 0

  private fun pruneLocked(c: Context, nowMs: Long = Calling.now()) {
    // An index row whose file is gone is dropped too.
    val look = index.look(dir(c), nowMs)
    val kept = CallMessageList.prune(mutable.value, nowMs, look.lastMs).filter { hasFile(c, it) }
    if (!commit(c, kept, nowMs, look) && !(freeExpired(c, nowMs, look) && commit(c, kept, nowMs, look))) return
    val keep = kept.map { it.id + SEALED }.toSet() + "key.bin"
    index.sweep(dir(c), keep, nowMs, look.uncountedMs) { name -> name.endsWith(PART) && name.removeSuffix(PART) in inflight }
  }

  /**
   * The index can't be written, most likely because the storage is full. What is older than 30 days goes all the same:
   * its row that stays behind in the index is dropped when it is read without its file. Nothing else goes. The new
   * ages are only known here until the index is written. A restart before that goes back to the last ones written and
   * their clock. True when that freed something.
   */
  private fun freeExpired(c: Context, nowMs: Long, look: SealedIndex.Look): Boolean {
    val before = mutable.value.size
    // Without its file it was deleted before, and only the old index still names it.
    val left = CallMessageList.withoutExpired(mutable.value, nowMs, look.lastMs).filter { hasFile(c, it) }
    show(c, left)
    index.looked(dir(c), nowMs, look, left.maxOfOrNull { it.uncountedMs } ?: 0L, rowsSaved = false)
    return left.size < before
  }

  private fun hasFile(c: Context, m: CallMessage): Boolean = File(dir(c), m.id + SEALED).exists()

  /** The index first: only once it is written do the files of rows that left go. False, and nothing changed, if it wasn't. */
  private fun commit(c: Context, list: List<CallMessage>, nowMs: Long, look: SealedIndex.Look): Boolean {
    if ((unwritten || list != mutable.value || !File(dir(c), INDEX).exists()) && !write(c, list)) return false
    show(c, list)
    // After the index, which has what this look found out about each message's age.
    index.looked(dir(c), nowMs, look, list.maxOfOrNull { it.uncountedMs } ?: 0L, rowsSaved = true)
    return true
  }

  /** Someone watched or deleted a message: that counts here even while the index can't be written. */
  private fun save(c: Context, list: List<CallMessage>) {
    if (unwritten || list != mutable.value || !File(dir(c), INDEX).exists()) write(c, list)
    show(c, list)
  }

  private fun show(c: Context, list: List<CallMessage>) {
    // Out of the list (too old, too many, deleted): the file goes with its row, not only at the next sweep.
    val ids = list.mapTo(HashSet()) { it.id }
    mutable.value.filterNot { it.id in ids }.forEach { file(c, it.id)?.delete() }
    mutable.value = list
  }

  private fun write(c: Context, list: List<CallMessage>): Boolean {
    val written = index.mayWrite(dir(c)) && runCatching { SealedIndex.replace(File(dir(c), INDEX), CallMessageList.encode(list)) }
        .onFailure { Log.w(TAG, "message index not saved", it) }.isSuccess
    unwritten = !written
    return written
  }

  /** Fails the upload once its time is up, whatever the sender's pace. */
  private class Deadline(private val out: CallMessageCrypto.Opener, private val atMs: Long) : OutputStream() {
    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
    override fun write(b: ByteArray, off: Int, len: Int) {
      if (System.currentTimeMillis() > atMs) throw CallMessageCrypto.Tampered("upload too slow")
      out.write(b, off, len)
    }
  }
}
