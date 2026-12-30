/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.io.File

/**
 * A tiny time-to-live cache for the raw response of a network fetch, one file per key ([HttpCacheFiles]).
 * Generalizes the "cache the last good value + a timestamp, serve it while fresh, and fall back to
 * the stale copy when the network fails" pattern that [Weather]'s geolocation cache pioneered.
 *
 * Every network-backed widget (crypto, news, stocks, options) uses this so it:
 *   1. renders the last value **instantly** on open (no blank card while the fetch runs),
 *   2. survives rate limits / offline by serving the stale copy, and
 *   3. can show an "as of HH:MM" freshness stamp via [ageMs].
 *
 * Values are opaque strings — callers cache the raw JSON/text and parse it themselves, so this
 * stays serialization-agnostic (matches the org.json-at-the-call-site convention). Immutable in
 * spirit: reads never mutate; [put] replaces rather than edits in place.
 *
 * Every call reads or writes the disk: not for the main thread. Nothing is kept in memory, and a value that could not
 * be saved is simply downloaded again.
 */
object HttpCache {

  private const val TAG = "ImmortalHttpCache"
  private const val DIR = "http_cache"
  /** The one preferences file that held everything before; emptied into files once, then deleted. */
  private const val OLD_PREFS = "immortal_http_cache"

  private var opened: Pair<File, HttpCacheFiles>? = null // guarded by this

  /** In no_backup: a cache belongs in no backup. That folder is null only on a JVM test mock. */
  private fun files(c: Context): HttpCacheFiles? {
    val app = c.applicationContext ?: c
    val dir = app.noBackupFilesDir?.let { File(it, DIR) } ?: return null
    return synchronized(this) {
      opened?.takeIf { it.first == dir }?.second
          ?: HttpCacheFiles(dir, OldPrefs(app), { Log.w(TAG, it) }).also { opened = dir to it }
    }
  }

  private class OldPrefs(private val app: Context) : HttpCacheOldStore {
    override fun entries(): Map<String, HttpCacheEntry> {
      val all = app.getSharedPreferences(OLD_PREFS, Context.MODE_PRIVATE).all
      return all.keys.filter { it.startsWith(OLD_VALUE) }.mapNotNull { name ->
        val key = name.removePrefix(OLD_VALUE)
        (all[name] as? String)?.let { key to HttpCacheEntry(it, all[OLD_TIME + key] as? Long ?: 0L) }
      }.toMap()
    }

    // Also drops the copy Android keeps in memory.
    override fun delete(): Boolean = app.deleteSharedPreferences(OLD_PREFS)
  }

  /** The cached value for [key], or null if never stored. Does not consider freshness. */
  fun get(context: Context, key: String): String? = files(context)?.get(key)?.value

  /** Milliseconds since [key] was last stored, or null if never stored. Use for "as of" stamps. */
  fun ageMs(context: Context, key: String, now: Long = System.currentTimeMillis()): Long? {
    return updatedAt(context, key)?.let { ageOf(it, now) }
  }

  /** The epoch-millis timestamp of the last [put] for [key], or null if never stored. */
  fun updatedAt(context: Context, key: String): Long? = files(context)?.savedAt(key)

  /**
   * Store [value] for [key], stamping it with the current time. Replaces any prior value; when it can't be saved
   * (disk full) the prior one stays, with its own time.
   */
  fun put(context: Context, key: String, value: String, now: Long = System.currentTimeMillis()) {
    files(context)?.put(key, value, now)
  }

  /**
   * The core "fetch with fallback" helper. Returns the cached value if it's still within [ttlMs];
   * otherwise runs [fetch] (a blocking network call — invoke from a background dispatcher), caches
   * and returns a non-null result, and on a null/failed fetch falls back to the stale cached value
   * (which may itself be null if we've never succeeded). Never throws — [fetch] failures degrade
   * to the last good value or null.
   *
   * @param ttlMs how long a cached value is considered fresh enough to skip the network entirely.
   */
  fun getOrFetch(
      context: Context,
      key: String,
      ttlMs: Long,
      now: Long = System.currentTimeMillis(),
      fetch: () -> String?,
  ): String? {
    val saved = files(context)?.get(key)
    val cached = saved?.value
    val age = saved?.savedAtMs?.takeIf { it > 0L }?.let { ageOf(it, now) }
    if (cached != null && age != null && age < ttlMs) return cached
    val fresh = runCatching { fetch() }.getOrNull()
    return if (fresh != null) {
      put(context, key, fresh, now)
      fresh
    } else {
      cached // stale-but-present beats nothing when the network is down
    }
  }

  /** A time ahead of the clock counts as just now. */
  private fun ageOf(savedAtMs: Long, now: Long): Long = (now - savedAtMs).coerceAtLeast(0L)

  private const val OLD_VALUE = "v:"
  private const val OLD_TIME = "t:"
}
