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
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/**
 * This Portal's replica of the household list. The in-memory [state] is the source of truth;
 * every change is persisted (atomically, off the caller's thread) and published through a
 * [StateFlow] that Compose collects on the main thread. Mutations are serialized on one lock, so
 * screen taps, phone batches (HTTP pool threads) and peer exchanges can't interleave.
 */
internal object HouseholdListStore {
  private const val TAG = "ImmortalHouseholdList"
  private const val FILE = "household_list.json"
  private const val PREFS = "immortal_household_list"
  private const val MIGRATED = "migrated_todo"
  private const val MIGRATED_LATE = "migrated_todo_late"
  private const val MIGRATION_SEEN = "migration_dialog_seen"

  /** Where a change came from; remote ones mark arrivals on the widget. */
  enum class Source { LOCAL, PHONE, PEER }

  fun interface Listener { fun onChanged(context: Context, before: HouseholdListState, after: HouseholdListState, source: Source) }

  private val lock = Any()
  private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "immortal-household-list-io").apply { isDaemon = true } }
  private val flow = MutableStateFlow(HouseholdListState())
  @Volatile private var loaded = false
  @Volatile var clock: () -> Long = System::currentTimeMillis
  @Volatile private var listener: Listener? = null

  val state: StateFlow<HouseholdListState> get() = flow

  fun setListener(l: Listener) { listener = l }

  fun current(context: Context): HouseholdListState { ensureLoaded(context); return flow.value }

  /** Loads the saved replica once (small file; [HouseholdListFeature] does it off the main thread). */
  fun ensureLoaded(context: Context) {
    if (loaded) return
    synchronized(lock) {
      if (loaded) return
      val app = context.applicationContext
      val read = runCatching { read(app) }.onFailure {
        // Keep the unreadable file for diagnosis instead of overwriting it with the next save.
        SavedFiles.setAside(File(app.filesDir, FILE), TAG, it)
      }
      flow.value = read.getOrNull() ?: HouseholdListState()
      loaded = true
    }
  }

  /**
   * Applies [change] atomically and returns its result. The new state is saved and announced only
   * when it differs from the old one.
   */
  fun <R> update(context: Context, source: Source, change: (HouseholdListState) -> Pair<HouseholdListState, R>): R {
    ensureLoaded(context)
    val app = context.applicationContext
    val (before, after, result) = synchronized(lock) {
      val before = flow.value
      val (next, result) = change(before)
      val pruned = HouseholdListOps.prune(next, clock())
      if (pruned != before) {
        flow.value = pruned
        persist(app, pruned)
      }
      Triple(before, pruned, result)
    }
    if (before != after) runCatching { listener?.onChanged(app, before, after, source) }
        .onFailure { Log.w(TAG, "list change listener failed", it) }
    return result
  }

  /** Convenience for screen taps: applies one [HouseholdListOps] edit made on this Portal. */
  fun edit(context: Context, op: (HouseholdListState) -> HouseholdListOps.Result): HouseholdListOps.Outcome =
      update(context, Source.LOCAL) { s -> op(s).let { it.state to it.outcome } }

  /** One-time merge of this Portal's old To-do list (README Q3). Safe to call on every start. */
  fun migrateTodosOnce(context: Context) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (prefs.getBoolean(MIGRATED, false)) return
    val todos = runCatching { TodoStore.load(context) }.getOrElse {
      Log.w(TAG, "old To-do list unreadable; not migrating it yet", it); return
    }
    val portal = HouseholdListText.cleanName(FleetConfig.name(context)) ?: "This Portal"
    update(context, Source.LOCAL) { s -> HouseholdListMigration.migrate(s, todos, portal, clock()) to Unit }
    prefs.edit().putBoolean(MIGRATED, true).putBoolean(MIGRATION_SEEN, todos.isEmpty()).apply()
  }

  /**
   * One more pass over the old To-do list: the Settings page kept adding to it after [migrateTodosOnce] had run, where
   * nothing else showed it (found 2026-12-22). The old list is left as it is.
   */
  fun migrateLateTodosOnce(context: Context) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (!prefs.getBoolean(MIGRATED, false) || prefs.getBoolean(MIGRATED_LATE, false)) return
    val todos = runCatching { TodoStore.load(context) }.getOrElse {
      Log.w(TAG, "old To-do list unreadable; its later items wait", it); return
    }
    val portal = HouseholdListText.cleanName(FleetConfig.name(context)) ?: "This Portal"
    update(context, Source.LOCAL) { s -> HouseholdListMigration.migrateLate(s, todos, portal, clock()) to Unit }
    prefs.edit().putBoolean(MIGRATED_LATE, true).apply()
  }

  /** The one-time "lists are now one" dialog copy, until it has been shown. */
  fun pendingMigrationDialog(context: Context): HouseholdListMigration.Summary? {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (prefs.getBoolean(MIGRATION_SEEN, true)) return null
    return HouseholdListMigration.summary(current(context))
  }

  fun markMigrationDialogSeen(context: Context) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(MIGRATION_SEEN, true).apply()
  }

  /**
   * The list in a backup of this file made at [madeMs]. Throws when it holds none; a damaged item is left out whole.
   * This clock may be behind: the items were not from the future when the backup was made.
   */
  fun fromBackup(bytes: ByteArray, madeMs: Long): HouseholdListState {
    val saved = HouseholdListCodec.decodeSaved(JSONObject(String(bytes, Charsets.UTF_8)), maxOf(clock(), madeMs))
        ?: error("the list in the backup failed validation")
    if (saved.damaged) Log.w(TAG, "some items in the backup are damaged and left out")
    return saved.state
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
  fun restore(context: Context, saved: HouseholdListState, bringBack: ((HouseholdListState) -> HouseholdListState)? = null): HouseholdListState {
    ensureLoaded(context)
    val app = context.applicationContext
    val (before, after) = synchronized(lock) {
      val before = flow.value
      val after = HouseholdListOps.prune(bringBack?.invoke(before) ?: saved, clock())
      persistNow(app, after)
      flow.value = after
      before to after
    }
    // PEER: the items came from elsewhere, so they are marked as new, and they are no edits made here while offline.
    if (before != after) runCatching { listener?.onChanged(app, before, after, Source.PEER) }
        .onFailure { Log.w(TAG, "list change listener failed", it) }
    return before
  }

  private fun file(context: Context) = AtomicFile(File(context.filesDir, FILE))

  private fun read(context: Context): HouseholdListState? {
    val f = file(context)
    if (!f.baseFile.exists()) return null
    return decode(f.baseFile, f.readFully(), clock())
  }

  /** The clock may still be behind at boot; the items were not from the future when [file] was written. */
  internal fun decode(file: File, bytes: ByteArray, nowMs: Long): HouseholdListState {
    val saved = HouseholdListCodec.decodeSaved(JSONObject(String(bytes, Charsets.UTF_8)), maxOf(nowMs, file.lastModified()))
        ?: error("saved household list failed validation")
    if (saved.damaged) SavedFiles.keepDamaged(file, TAG)
    return saved.state
  }

  private fun persist(context: Context, s: HouseholdListState) {
    val f = file(context)
    val bytes = encode(s)
    writer.execute { runCatching { write(f, bytes) }.onFailure { Log.w(TAG, "couldn't save household list", it) } }
  }

  /** As [persist], but returns once it is saved, after any save still waiting. Throws when it couldn't be. */
  private fun persistNow(context: Context, s: HouseholdListState) {
    val f = file(context)
    val bytes = encode(s)
    try {
      writer.submit(Runnable { write(f, bytes) }).get()
    } catch (e: ExecutionException) {
      throw e.cause ?: e
    }
  }

  private fun encode(s: HouseholdListState): ByteArray = HouseholdListCodec.encodeState(s).toString().toByteArray(Charsets.UTF_8)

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
