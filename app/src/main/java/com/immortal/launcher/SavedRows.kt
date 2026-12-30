/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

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
   * such text. Only the newest is kept. The log never has what was saved.
   */
  fun <T : Any> keepDamaged(prefs: SharedPreferences, key: String, tag: String, row: (JSONObject) -> T?) =
      keepDamagedText(prefs, key, tag) { read(it, row) }

  /** [keepDamaged] for a text that is more than a list of objects: [read] tells what it holds. */
  fun keepDamagedText(prefs: SharedPreferences, key: String, tag: String, read: (String?) -> Read<*>) {
    val raw = prefs.getString(key, null)
    val found = read(raw)
    if (!found.damaged || prefs.getString(key + ASIDE, null) == raw) return
    prefs.edit().putString(key + ASIDE, raw).apply()
    Log.w(tag, "what is saved as $key is damaged: ${found.rows.size} entries could be read, the old text is kept as $key$ASIDE")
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
