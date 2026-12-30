/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The user's news feed subscriptions for the headlines widget. Stored as a small JSON array in
 * SharedPreferences (same shape as [CameraConfig]). Each feed is a public RSS/Atom URL plus an
 * optional short display name — the "paste a public URL" model, like [CalendarFeed]'s ICS links.
 * Keyless: RSS/Atom needs no account, so there's no secret here.
 */
object NewsConfig {

  private const val PREFS = "immortal_news"
  private const val KEY = "feeds"
  private const val TAG = "NewsConfig"

  /** One subscription. [url] is the RSS/Atom endpoint; [name] labels the source on the tile. */
  data class Feed(val id: Long, val name: String, val url: String)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  // Reuse the pure decode for unchanged stored JSON so a Home resume re-reads the preference without
  // re-parsing it on the main thread (same pattern as HomeWidgetStore/UserLayout).
  private val snapshot = ParsedLayoutSnapshot<List<Feed>>(emptyList(), ::decode)

  @Synchronized
  fun load(context: Context): List<Feed> {
    val raw = prefs(context).getString(KEY, null) ?: return emptyList()
    return snapshot.read(raw)
  }

  private fun decode(raw: String): List<Feed> {
    val rows = SavedRows.read(raw, ::row).rows.filter { it.optString("url", "").isNotBlank() }
    val storedIds = rows.map(::storedId)
    // Reserve later rows too: a replacement must not steal another feed's ID.
    val reserved = storedIds.filterNotNull().toHashSet()
    val used = HashSet<Long>()
    var replacement = 0L
    return rows.mapIndexed { index, o ->
      val original = storedIds[index]
      val id = if (original != null && original !in used) original else {
        while (replacement in reserved || replacement in used) replacement = nextId(replacement)
        replacement
      }
      used.add(id)
      Feed(id, o.optString("name", "").trim(), o.optString("url", "").trim())
    }
  }

  /** An entry without an address says no more than its name; it isn't dropped silently ([SavedRows.keepDamaged]). */
  private fun row(o: JSONObject): JSONObject? = o.takeIf { it.has("url") }

  private fun storedId(o: JSONObject): Long? {
    val id = o.optLong("id", Long.MIN_VALUE)
    // Distinct defaults detect missing/unconvertible values while retaining a real minimum ID.
    return if (id != Long.MIN_VALUE || o.optLong("id", Long.MAX_VALUE) == id) id else null
  }

  private fun nextId(id: Long): Long = if (id == Long.MAX_VALUE) Long.MIN_VALUE else id + 1

  private fun save(context: Context, feeds: List<Feed>, removal: Boolean = false) {
    SavedRows.keepDamaged(prefs(context), KEY, TAG, ::row, removal)
    val arr = JSONArray()
    feeds.forEach { f -> arr.put(JSONObject().put("id", f.id).put("name", f.name).put("url", f.url)) }
    prefs(context).edit().putString(KEY, arr.toString()).apply()
  }

  /** False when nothing was added: a blank address, or a feed already in the list. */
  @Synchronized
  fun add(context: Context, name: String, url: String): Boolean {
    val clean = url.trim()
    if (clean.isBlank()) return false
    val feeds = load(context)
    if (feeds.any { it.url.trimEnd('/') == clean.trimEnd('/') }) return false
    val ids = feeds.mapTo(HashSet()) { it.id }
    var id = System.currentTimeMillis()
    while (id in ids) id = nextId(id)
    save(context, feeds + Feed(id, name.trim(), clean))
    return true
  }

  @Synchronized
  fun remove(context: Context, id: Long) {
    val feeds = load(context)
    val updated = feeds.filterNot { it.id == id }
    save(context, updated, removal = updated.size < feeds.size)
  }
}
