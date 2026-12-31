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
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * This Portal's reminders replica, in app-private storage (excluded from backups like the rest of
 * `filesDir`). In memory is the source of truth; every change is pruned, saved (atomic file, off
 * the caller's thread) and published as a [StateFlow]. Mutations are serialized on one lock.
 */
internal object ReminderStore {
  private const val TAG = "HearthpaneReminders"
  private const val FILE = "household_reminders.json"

  /** [RESTORE]: from a backup, so what was due before now is over and must not ring ([ReminderAlerts.onChanged]). */
  enum class Source { LOCAL, PHONE, JARVIS, PEER, RESTORE }

  fun interface Listener { fun onChanged(context: Context, before: ReminderState, after: ReminderState, source: Source) }

  private val lock = Any()
  private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "hearthpane-reminders-io").apply { isDaemon = true } }
  private val flow = MutableStateFlow(ReminderState())
  @Volatile private var loaded = false
  @Volatile private var listener: Listener? = null
  @Volatile internal var clock: () -> Long = System::currentTimeMillis

  val state: StateFlow<ReminderState> get() = flow

  fun setListener(l: Listener) { listener = l }

  fun current(context: Context): ReminderState { ensureLoaded(context); return flow.value }

  fun ensureLoaded(context: Context) {
    if (loaded) return
    synchronized(lock) {
      if (loaded) return
      val app = context.applicationContext
      val read = runCatching { read(app) }.onFailure {
        SavedFiles.setAside(File(app.filesDir, FILE), TAG, it)
      }
      flow.value = read.getOrNull()?.let { ReminderOps.prune(it, clock()) } ?: ReminderState()
      loaded = true
    }
  }

  /** Applies [change] atomically; saves and announces only a real change. */
  fun <R> update(context: Context, source: Source, change: (ReminderState) -> Pair<ReminderState, R>): R {
    ensureLoaded(context)
    val app = context.applicationContext
    val (before, after, result) = synchronized(lock) {
      val before = flow.value
      val (next, result) = change(before)
      val pruned = ReminderOps.prune(next, clock())
      if (pruned != before) {
        flow.value = pruned
        persist(app, pruned)
      }
      Triple(before, pruned, result)
    }
    if (before != after) runCatching { listener?.onChanged(app, before, after, source) }
        .onFailure { Log.w(TAG, "reminders change listener failed", it) }
    return result
  }

  /** Applies one edit; a refusal leaves the state as it was. */
  fun apply(context: Context, source: Source, edit: (ReminderState) -> ReminderResult): ReminderResult =
      update(context, source) { s ->
        when (val r = edit(s)) {
          is ReminderResult.Ok -> r.state to r
          is ReminderResult.Refused -> s to r
        }
      }

  /** The reminders in a backup of this file. Throws when it holds none; a damaged entry is left out whole. */
  fun fromBackup(bytes: ByteArray): ReminderState {
    val json = JSONObject(String(bytes, Charsets.UTF_8))
    val state = ReminderCodec.decodeState(json) ?: error("reminders in the backup failed validation")
    if (ReminderCodec.hasDamage(json, state)) Log.w(TAG, "some reminders in the backup are damaged and left out")
    return state
  }

  /**
   * Puts [saved] ([fromBackup]) in place of what is here, on disk and on screen, and returns what was here, for
   * [putBack]. Throws when it can't be saved: then everything is as it was. One that is private now stays private.
   *
   * Other Portals: a restore replaces this Portal's copy only. The entries keep the versions they were saved with, so
   * what another Portal has that is newer, a deletion too, wins at the next exchange: a restore here brings nothing back
   * that was deleted there. The price: a deletion made here that the others have heard of comes back from them as well.
   * [bringBack] gives, from what is here now, what to restore instead of [saved]: see [BroughtBack].
   */
  fun restore(context: Context, saved: ReminderState, bringBack: ((ReminderState) -> ReminderState)? = null): ReminderState =
      replace(context, Source.RESTORE) { now -> keepPrivate(bringBack?.invoke(now) ?: saved, now) }

  /** Undoes [restore], which returned [before]. */
  fun putBack(context: Context, before: ReminderState): ReminderState = replace(context, Source.PEER) { before }

  /** One made private since the backup stays private, and its owner's: the backup must not show it to the others. */
  private fun keepPrivate(saved: ReminderState, now: ReminderState): ReminderState =
      ReminderState(saved.reminders.mapValues { (id, r) ->
        val held = now.reminders[id]
        if (held?.private == true && !r.private) r.copy(private = true, person = held.person, personName = held.personName)
        else r
      })

  private fun replace(context: Context, source: Source, next: (ReminderState) -> ReminderState): ReminderState {
    ensureLoaded(context)
    val app = context.applicationContext
    val (before, after) = synchronized(lock) {
      val before = flow.value
      val after = ReminderOps.prune(next(before), clock())
      persistNow(app, after)
      flow.value = after
      before to after
    }
    // Told even when nothing differs: the restore has replaced what was saved about past announcements.
    runCatching { listener?.onChanged(app, before, after, source) }
        .onFailure { Log.w(TAG, "reminders change listener failed", it) }
    return before
  }

  private fun file(context: Context) = AtomicFile(File(context.filesDir, FILE))

  private fun read(context: Context): ReminderState? {
    val f = file(context)
    if (!f.baseFile.exists()) return null
    return decode(f.baseFile, f.readFully())
  }

  /** A damaged entry is left out whole; the file with it is kept before the next save. */
  internal fun decode(file: File, bytes: ByteArray): ReminderState {
    val json = JSONObject(String(bytes, Charsets.UTF_8))
    val state = ReminderCodec.decodeState(json) ?: error("saved reminders failed validation")
    if (ReminderCodec.hasDamage(json, state)) SavedFiles.keepDamaged(file, TAG)
    return state
  }

  private fun persist(context: Context, s: ReminderState) {
    val f = file(context)
    val bytes = encode(s)
    writer.execute { runCatching { write(f, bytes) }.onFailure { Log.w(TAG, "couldn't save reminders", it) } }
  }

  /** As [persist], but returns once it is saved, after any save still waiting. Throws when it couldn't be. */
  private fun persistNow(context: Context, s: ReminderState) {
    val f = file(context)
    val bytes = encode(s)
    try {
      writer.submit(Runnable { write(f, bytes) }).get()
    } catch (e: ExecutionException) {
      throw e.cause ?: e
    }
  }

  private fun encode(s: ReminderState): ByteArray = ReminderCodec.encodeState(s).toString().toByteArray(Charsets.UTF_8)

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
