/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import org.json.JSONObject

/**
 * One Portal's music history and what it tells the others. [send] broadcasts to the household (false: no key yet);
 * [now] is the wall clock and [elapsed] the time since boot, which nothing can set. Any thread.
 *
 * A "Clear on every Portal" is sent again with each play here, for Portals that were off. A missed clear is better
 * than lost history, so: a repeat is applied once per Portal, and one is only sent while the wall clock still stands
 * where it stood against [elapsed] when the clear was noted. A clock corrected since (or a reboot, which can't be told
 * from it) means the time may be wrong, and it could delete songs played after the clear.
 */
internal class MusicHistoryStore(
    private val prefs: () -> SharedPreferences,
    private val send: (type: String, body: JSONObject) -> Boolean,
    private val now: () -> Long,
    private val elapsed: () -> Long,
) {
  private val flow = MutableStateFlow<List<MusicPlay>>(emptyList())
  /** Newest first. */
  val plays: StateFlow<List<MusicPlay>> = flow.asStateFlow()

  private var loaded = false // guarded by this

  /**
   * Reads the saved list, once. Every change does so first: one from another Portal can come before the start-up load,
   * and must not be saved over the list. A damaged one is kept aside ([SavedRows]).
   */
  @Synchronized
  fun load() {
    if (loaded) return
    val saved = runCatching {
      val p = prefs()
      SavedRows.keepDamagedText(p, KEY, TAG, MusicHistoryCodec::readList)
      MusicHistoryCodec.decodeList(p.getString(KEY, null), now())
    }.onFailure { Log.w(TAG, "history unreadable: ${it.javaClass.simpleName}") }.getOrDefault(emptyList())
    flow.value = saved
    loaded = true
  }

  /** A song started here. */
  fun played(play: MusicPlay) {
    change { MusicHistory.record(it, play) }
    tell(MusicHistoryCodec.PLAYED, MusicHistoryCodec.encodeWire(play))
    clearToRepeat()?.let { tell(MusicHistoryCodec.CHANGE, MusicHistoryCodec.encodeChange(MusicHistoryCodec.Change.ClearAgain(it))) }
  }

  /** Here everything goes, also while the clock isn't set yet and every song seems to come from later. */
  fun clear() {
    val clear = MusicHistoryCodec.Change.Clear(now())
    apply(clear)
    if (clear.atMs < SavedRows.CLOCK_SET_MS) change { emptyList() }
    tell(MusicHistoryCodec.CHANGE, MusicHistoryCodec.encodeChange(clear))
  }

  fun remove(videoId: String) =
      MusicHistoryCodec.Change.Remove(videoId).let { apply(it); tell(MusicHistoryCodec.CHANGE, MusicHistoryCodec.encodeChange(it)) }

  /** A household message from another Portal. */
  fun receive(type: String, body: JSONObject) {
    if (type == MusicHistoryCodec.PLAYED) MusicHistoryCodec.decodeWire(body, now())?.let { play -> change { MusicHistory.record(it, play) } }
    else MusicHistoryCodec.decodeChange(body)?.let(::apply)
  }

  private fun apply(change: MusicHistoryCodec.Change) = when (change) {
    is MusicHistoryCodec.Change.Clear -> clearTo(change.atMs, again = false)
    is MusicHistoryCodec.Change.ClearAgain -> clearTo(change.atMs, again = true)
    is MusicHistoryCodec.Change.Remove -> {
      change { MusicHistory.remove(it, change.videoId) }
      SavedRows.dropKept(prefs(), KEY)
    }
  }

  @Synchronized
  private fun clearTo(atMs: Long, again: Boolean) {
    val latest = now() + MusicHistoryCodec.MAX_FUTURE_MS
    if (atMs > latest) return
    val p = prefs()
    // One noted while this clock ran ahead must not stand in the way of real ones.
    val applied = p.getLong(KEY_APPLIED, 0L).takeIf { it <= latest } ?: 0L
    if (again && atMs <= applied) return
    val edit = p.edit().putLong(KEY_APPLIED, maxOf(applied, atMs))
    if (atMs > (noted(p) ?: 0L)) edit.putLong(KEY_CLEARED, atMs).putLong(KEY_CLEARED_BOOT, now() - elapsed())
    edit.apply()
    change { MusicHistory.clearedAt(it, atMs) }
    SavedRows.dropKept(p, KEY)
  }

  @Synchronized
  private fun clearToRepeat(): Long? = noted(prefs())?.takeIf { it <= now() && now() - it < REPEAT_FOR_MS }

  /** The clear kept for repeating; null once the clock has been moved since it was noted. */
  private fun noted(p: SharedPreferences): Long? {
    val at = p.getLong(KEY_CLEARED, 0L).takeIf { it > 0L } ?: return null
    val moved = kotlin.math.abs(now() - elapsed() - p.getLong(KEY_CLEARED_BOOT, 0L)) > CLOCK_DRIFT_MS
    if (!moved && at <= now() + MusicHistoryCodec.MAX_FUTURE_MS) return at
    p.edit().remove(KEY_CLEARED).remove(KEY_CLEARED_BOOT).apply()
    return null
  }

  private fun tell(type: String, body: JSONObject) {
    if (!send(type, body)) Log.i(TAG, "kept on this Portal only (no household key yet)")
  }

  /** Atomic update + asynchronous save. */
  private fun change(f: (List<MusicPlay>) -> List<MusicPlay>) {
    load()
    val next = flow.updateAndGet(f)
    runCatching { prefs().edit().putString(KEY, MusicHistoryCodec.encodeList(next)).apply() }
        .onFailure { Log.w(TAG, "history save failed: ${it.javaClass.simpleName}") }
  }

  internal companion object {
    private const val TAG = "HearthpaneMusicHistory"
    private const val KEY = "plays_v1"
    private const val KEY_CLEARED = "cleared_at"
    /** When this boot began by the wall clock, at the moment the clear was noted. */
    private const val KEY_CLEARED_BOOT = "cleared_boot"
    private const val KEY_APPLIED = "clear_applied"
    const val REPEAT_FOR_MS = 30 * 24 * 60 * 60_000L
    /** Small automatic corrections are normal; more than this is a clock that was wrong. */
    const val CLOCK_DRIFT_MS = 30_000L
  }
}
