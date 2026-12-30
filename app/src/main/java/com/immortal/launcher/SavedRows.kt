/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * A small saved JSON list that may be damaged. One bad entry costs only itself, and of a text that breaks off, what
 * stands before the break still counts. Reading never writes; [keepDamaged] belongs before each save.
 */
internal object SavedRows {
  private const val ASIDE = "_damaged"
  private const val ASIDE_AT = "_damaged_at"
  const val KEPT_MS = 30L * 24 * 60 * 60_000
  private const val AHEAD_MS = 24L * 60 * 60_000
  /**
   * 30 December 2026: a clock before it isn't set yet (it can be behind at boot). The only such date, for every store.
   * The version bump sets it to the start of the release's day (UTC). What was dated before it may still be right.
   */
  const val CLOCK_SET_MS = 1_798_588_800_000L

  /** Every preference file and key whose damaged text is kept. */
  val PLACES = listOf(
      "immortal_timers" to "timers",
      "immortal_shared_timers" to "timers",
      "immortal_cameras" to "cameras",
      "immortal_news" to "feeds",
      "immortal_ha" to "entities",
      "immortal_share_notes" to "notes",
      "hearthpane_calling_data" to "peers",
      "hearthpane_calling_data" to "history",
      "immortal_crypto" to "coins",
      "immortal_stocks" to "tickers",
      "immortal_options" to "tickers",
      "immortal_home_routines" to "routines",
      "immortal_routines" to "runs",
      "immortal_settings_sync" to "ledger",
      "immortal_home_widgets" to "widgets",
      "immortal_layout" to "assignments",
      "immortal_layout" to "home_order",
      "immortal_layout" to "grid_order",
      "immortal_layout" to "grid_slots",
      "immortal_settings" to "world_clock_labels",
      "music_history" to "plays_v1",
      "music_recent_searches" to "searches_v1",
  )

  /** [damaged]: something in the text gave no row. */
  data class Read<T>(val rows: List<T>, val damaged: Boolean)

  /** [row] says what an entry is; null or a [JSONException] means it can't be used. */
  fun <T : Any> read(raw: String?, row: (JSONObject) -> T?): Read<T> = readValues(raw) { (it as? JSONObject)?.let(row) }

  /** [read] for a list of anything, such as names. */
  fun <T : Any> readValues(raw: String?, value: (Any?) -> T?): Read<T> {
    if (raw.isNullOrBlank()) return Read(emptyList(), damaged = false)
    val whole = try {
      JSONArray(raw).let { array -> List(array.length()) { array.opt(it) } }
    } catch (_: JSONException) {
      null
    }
    val entries = whole ?: beforeTheBreak(raw)
    val rows = entries.mapNotNull { entry ->
      try {
        value(entry)
      } catch (_: JSONException) {
        null
      }
    }
    return Read(rows, damaged = whole == null || rows.size < entries.size)
  }

  /**
   * Before the list under [key] is saved over: a damaged text is kept as it is next to it, and logged, once for each
   * such text. Only the newest is kept, for [KEPT_MS] at most, and never in a backup ([isKept]). With [removal] the
   * household takes an entry out or changes it: the old text may still have it (a camera's password), so it goes too.
   * The log never has what was saved. A list with a kept text belongs in [PLACES].
   */
  fun <T : Any> keepDamaged(
      prefs: SharedPreferences, key: String, tag: String, row: (JSONObject) -> T?, removal: Boolean = false,
  ) = keepDamagedText(prefs, key, tag, { read(it, row) }, removal)

  /** [keepDamaged] for a text that is more than a list of objects: [read] tells what it holds. */
  fun keepDamagedText(
      prefs: SharedPreferences, key: String, tag: String, read: (String?) -> Read<*>, removal: Boolean = false,
  ) {
    val raw = prefs.getString(key, null)
    val found = read(raw)
    val fresh = found.damaged && prefs.getString(key + ASIDE, null) != raw
    if (fresh) Log.w(tag, "what is saved as $key is damaged: ${found.rows.size} entries could be read, " +
        if (removal) "the rest goes with the removed one" else "the old text is kept as $key$ASIDE")
    if (removal) dropKept(prefs, key)
    else if (fresh) {
      val now = System.currentTimeMillis()
      val edit = prefs.edit().putString(key + ASIDE, raw)
      // Without a date, [dropOld] gives it one once the clock is set.
      (if (now >= CLOCK_SET_MS) edit.putLong(key + ASIDE_AT, now) else edit.remove(key + ASIDE_AT)).apply()
    }
  }

  /** The household removed or changed an entry of the list under [key]. */
  fun dropKept(prefs: SharedPreferences, key: String) {
    if (prefs.contains(key + ASIDE)) prefs.edit().remove(key + ASIDE).remove(key + ASIDE_AT).apply()
  }

  /**
   * The date of something kept for [keepMs]. Dated while the clock wasn't set yet, it counts from now on once that is; a
   * date less than [keepMs] before [CLOCK_SET_MS] may be right and stays. So does one up to a day ahead; further ahead
   * the clock was wrong, and it would be kept far too long. That date stays beside the new one, and counts again once
   * the clock has reached it: maybe it was this clock that was behind.
   */
  fun dated(date: Dated, nowMs: Long, keepMs: Long): Dated {
    val (atMs, laterMs) = date
    return when {
      nowMs < CLOCK_SET_MS -> date
      laterMs != null && laterMs <= nowMs -> Dated(maxOf(atMs, laterMs))
      atMs > nowMs + AHEAD_MS -> Dated(nowMs, maxOf(atMs, laterMs ?: atMs))
      atMs < CLOCK_SET_MS - keepMs -> Dated(nowMs, laterMs)
      else -> date
    }
  }

  /** A date, and the later one it replaced while that was far ahead of the clock. */
  data class Dated(val atMs: Long, val laterMs: Long? = null)

  /** Not for a backup: a kept text may have an address with its password. */
  fun isKept(key: String): Boolean = key.endsWith(ASIDE) || key.endsWith(ASIDE_AT)

  /**
   * Drops each text kept for [KEPT_MS]. Days count only while the clock is set, and a date is never moved back.
   * Reads every list's file: off the main thread.
   */
  fun dropOld(context: Context, nowMs: Long = System.currentTimeMillis()) {
    if (nowMs < CLOCK_SET_MS) return
    for ((file, key) in PLACES) {
      val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
      if (!prefs.contains(key + ASIDE)) continue
      val at = prefs.getLong(key + ASIDE_AT, 0L)
      if (at < CLOCK_SET_MS - KEPT_MS) prefs.edit().putLong(key + ASIDE_AT, nowMs).apply()
      else if (nowMs - at >= KEPT_MS) dropKept(prefs, key)
    }
  }

  /** [read] for a saved object: its members in their order, each with what [value] says of it. */
  fun <T : Any> readMembers(raw: String?, value: (Any?) -> T?): Read<Pair<String, T>> {
    if (raw.isNullOrBlank()) return Read(emptyList(), damaged = false)
    val whole = try {
      JSONObject(raw).let { o -> o.keys().asSequence().map { it to o.opt(it) }.toList() }
    } catch (_: JSONException) {
      null
    }
    val members = whole ?: membersBeforeTheBreak(raw)
    val rows = members.mapNotNull { (key, saved) -> value(saved)?.let { key to it } }
    return Read(rows, damaged = whole == null || rows.size < members.size)
  }

  private fun membersBeforeTheBreak(raw: String): List<Pair<String, Any?>> {
    val found = mutableListOf<Pair<String, Any?>>()
    try {
      val text = JSONTokener(raw)
      if (text.nextClean() != '{') return found
      var next = text.nextClean()
      while (next != '}' && next != '\u0000') {
        if (next != ',') {
          text.back()
          val key = text.nextValue() as? String ?: return found
          if (text.nextClean() != ':') return found
          found += key to text.nextValue()
        }
        next = text.nextClean()
      }
    } catch (_: JSONException) {
      // As in [beforeTheBreak].
    }
    return found
  }

  private fun beforeTheBreak(raw: String): List<Any?> {
    val found = mutableListOf<Any?>()
    try {
      val text = JSONTokener(raw)
      if (text.nextClean() != '[') return found
      var next = text.nextClean()
      while (next != ']' && next != '\u0000') {
        if (next != ',') {
          text.back()
          found += text.nextValue()
        }
        next = text.nextClean()
      }
    } catch (_: JSONException) {
      // The break: what was found before it is the answer, and [Read.damaged] says so.
    }
    return found
  }
}
