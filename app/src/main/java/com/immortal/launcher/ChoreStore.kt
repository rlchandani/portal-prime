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
import org.json.JSONObject
import java.io.File
import java.util.TimeZone
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/**
 * This Portal's chores replica. In memory is the source of truth; every change is pruned, saved
 * (atomic file, off the caller's thread) and published as a [StateFlow]. Mutations from widget
 * taps, phone requests (HTTP threads) and peer exchanges are serialized on one lock.
 */
internal object ChoreStore {
  private const val TAG = "HearthpaneChores"
  private const val FILE = "household_chores.json"

  /** Where a change came from: celebrations chime only for LOCAL and PHONE (one room, not all). */
  enum class Source { LOCAL, PHONE, PEER }

  fun interface Listener { fun onChanged(context: Context, before: ChoreState, after: ChoreState, source: Source) }

  private val lock = Any()
  private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "hearthpane-chores-io").apply { isDaemon = true } }
  private val flow = MutableStateFlow(ChoreState())
  @Volatile private var loaded = false
  @Volatile private var listener: Listener? = null
  @Volatile internal var clock: () -> Long = System::currentTimeMillis
  @Volatile internal var zone: () -> TimeZone = TimeZone::getDefault

  val state: StateFlow<ChoreState> get() = flow

  fun today(): Int = ChoreDays.day(clock(), zone())

  fun setListener(l: Listener) { listener = l }

  fun current(context: Context): ChoreState { ensureLoaded(context); return flow.value }

  fun ensureLoaded(context: Context) {
    if (loaded) return
    synchronized(lock) {
      if (loaded) return
      val app = context.applicationContext
      val read = runCatching { read(app) }.onFailure {
        SavedFiles.setAside(File(app.filesDir, FILE), TAG, it)
      }
      flow.value = read.getOrNull()?.let { ChoreOps.prune(it, today()) } ?: ChoreState()
      loaded = true
    }
  }

  /**
   * Whether chores saved here couldn't be read, all or in part: the old file is still set aside. Reads the disk.
   * True for up to 30 days, also after a restart, so say it only where chores are missing.
   */
  fun lostSome(context: Context): Boolean = SavedFiles.aside(File(context.filesDir, FILE)).isFile

  /** Applies [change] atomically; saves and announces only a real change. Returns the change's result. */
  fun <R> update(context: Context, source: Source, change: (ChoreState) -> Pair<ChoreState, R>): R {
    ensureLoaded(context)
    val app = context.applicationContext
    val (before, after, result) = synchronized(lock) {
      val before = flow.value
      val (next, result) = change(before)
      val pruned = ChoreOps.prune(next, today())
      if (pruned != before) {
        flow.value = pruned
        persist(app, pruned)
      }
      Triple(before, pruned, result)
    }
    if (before != after) runCatching { listener?.onChanged(app, before, after, source) }
        .onFailure { Log.w(TAG, "chores change listener failed", it) }
    return result
  }

  /** Applies one edit; a refusal leaves the state as it was. */
  fun apply(context: Context, source: Source, edit: (ChoreState) -> ChoreResult): ChoreResult =
      update(context, source) { s ->
        when (val r = edit(s)) {
          is ChoreResult.Ok -> r.state to r
          is ChoreResult.Refused -> s to r
        }
      }

  /** The chores in a backup of this file. Throws when it holds none; a damaged entry is left out whole. */
  fun fromBackup(bytes: ByteArray): ChoreState {
    val json = JSONObject(String(bytes, Charsets.UTF_8))
    val state = ChoreCodec.decodeState(json) ?: error("chores in the backup failed validation")
    if (ChoreCodec.hasDamage(json, state)) Log.w(TAG, "some chores in the backup are damaged and left out")
    return state
  }

  /**
   * Puts [saved] ([fromBackup]) in place of what is here, on disk and on screen, and returns what was here; given back
   * to this, that undoes it. Throws when it can't be saved: then everything is as it was.
   *
   * Other Portals: a restore replaces this Portal's copy only. The entries keep the versions they were saved with, so
   * what another Portal has that is newer, a deletion too, wins at the next exchange: a restore here brings nothing back
   * that was deleted there. The price: a deletion made here that the others have heard of comes back from them as well.
   * [bringBack] gives, from what is here now, what to restore instead of [saved]: see [BroughtBack].
   */
  fun restore(context: Context, saved: ChoreState, bringBack: ((ChoreState) -> ChoreState)? = null): ChoreState {
    ensureLoaded(context)
    val app = context.applicationContext
    val (before, after) = synchronized(lock) {
      val before = flow.value
      val after = ChoreOps.prune(bringBack?.invoke(before) ?: saved, today())
      persistNow(app, after)
      flow.value = after
      before to after
    }
    // PEER: no chime. And told as no difference, so restored stars are no goal just reached: no banner either. The
    // listener needs the difference for nothing else.
    if (before != after) runCatching { listener?.onChanged(app, after, after, Source.PEER) }
        .onFailure { Log.w(TAG, "chores change listener failed", it) }
    return before
  }

  private fun file(context: Context) = AtomicFile(File(context.filesDir, FILE))

  private fun read(context: Context): ChoreState? {
    val f = file(context)
    if (!f.baseFile.exists()) return null
    return decode(f.baseFile, f.readFully())
  }

  /** A damaged entry is left out whole; the file with it is kept before the next save. */
  internal fun decode(file: File, bytes: ByteArray): ChoreState {
    val json = JSONObject(String(bytes, Charsets.UTF_8))
    val state = ChoreCodec.decodeState(json) ?: error("saved chores failed validation")
    if (ChoreCodec.hasDamage(json, state)) SavedFiles.keepDamaged(file, TAG)
    return state
  }

  private fun persist(context: Context, s: ChoreState) {
    val f = file(context)
    val bytes = encode(s)
    writer.execute { runCatching { write(f, bytes) }.onFailure { Log.w(TAG, "couldn't save chores", it) } }
  }

  /** As [persist], but returns once it is saved, after any save still waiting. Throws when it couldn't be. */
  private fun persistNow(context: Context, s: ChoreState) {
    val f = file(context)
    val bytes = encode(s)
    try {
      writer.submit(Runnable { write(f, bytes) }).get()
    } catch (e: ExecutionException) {
      throw e.cause ?: e
    }
  }

  private fun encode(s: ChoreState): ByteArray = ChoreCodec.encodeState(s).toString().toByteArray(Charsets.UTF_8)

  private fun write(f: AtomicFile, bytes: ByteArray) {
    val out = f.startWrite()
    try {
      out.write(bytes)
      f.finishWrite(out)
    } catch (e: Exception) {
      f.failWrite(out)
      throw e
    }
  }
}
