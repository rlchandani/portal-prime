/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** [OtaReleaseLog] as text. A stored release passes the same checks as one from the feed before it is used again. */
internal object OtaReleaseCodec {
  private const val COUNTED_AT = "countedAt"
  private const val SEEN = "seen"
  private const val AGE = "ageMs"
  private const val RELEASE = "release"

  fun encode(log: OtaReleaseLog): String {
    val seen = JSONArray()
    log.seen.forEach { seen.put(JSONObject().put(AGE, it.ageMs).put(RELEASE, release(it.manifest))) }
    return JSONObject().put(SEEN, seen).apply { log.countedAtMs?.let { put(COUNTED_AT, it) } }.toString()
  }

  /**
   * Leaves out what is installed by now or no longer passes. A damaged part is reported to [damaged] and costs only
   * itself. Throws [JSONException] when [text] isn't a log at all.
   */
  fun decode(text: String, packageName: String, installedVersionCode: Long, sdkInt: Int,
             damaged: (JSONException) -> Unit = {}): OtaReleaseLog {
    val json = JSONObject(text)
    val seen = json.getJSONArray(SEEN)
    val releases = (0 until seen.length()).mapNotNull { index ->
      readable(damaged) {
        val entry = seen.getJSONObject(index)
        val checked = OtaManifestParser.parse(
            entry.getJSONObject(RELEASE).toString(), packageName, installedVersionCode, sdkInt)
        (checked as? OtaManifestResult.Valid)?.let { OtaSeen(it.manifest, entry.getLong(AGE).coerceAtLeast(0L)) }
      }
    }
    // Without it the ages stand and the count goes on from now.
    val countedAt = if (json.has(COUNTED_AT)) readable(damaged) { json.getLong(COUNTED_AT) } else null
    return OtaReleaseLog(releases, countedAt)
  }

  private fun <T> readable(damaged: (JSONException) -> Unit, read: () -> T?): T? = try {
    read()
  } catch (e: JSONException) {
    damaged(e)
    null
  }

  private fun release(m: OtaManifest): JSONObject = JSONObject()
      .put("schema", OtaConstants.SCHEMA)
      .put("packageName", m.packageName)
      .put("versionCode", m.versionCode)
      .put("versionName", m.versionName)
      .put("sha256", m.sha256)
      .put("size", m.size)
      .put("apkUrl", m.apkUrl)
      .put("minSdk", m.minSdk)
      .put("notes", m.notes)
}

/** Keeps the [OtaReleaseLog] across restarts. Only [OtaUpdater] calls it, and only while a wait is set. */
internal object OtaReleaseStore {
  private const val TAG = "HearthpaneOta"
  private const val PREFS = "hearthpane_ota" // runtime state: never in a backup
  private const val KEY_LOG = "releases_seen"

  /** Counted up to now, without writing. */
  fun read(context: Context, installedVersionCode: Long): OtaReleaseLog =
      OtaReleaseWait.counted(load(context, installedVersionCode), SystemClock.elapsedRealtime())

  /** Saves the time that passed, so a restart loses only what came after the last run. */
  fun count(context: Context, installedVersionCode: Long) = save(context, read(context, installedVersionCode))

  fun sighted(context: Context, installedVersionCode: Long, latest: OtaManifest): OtaReleaseLog =
      OtaReleaseWait.sighted(load(context, installedVersionCode), latest, SystemClock.elapsedRealtime())
          .also { save(context, it) }

  /** The feed offers nothing newer than what is installed: whatever still waited was withdrawn. */
  fun clear(context: Context) = prefs(context).edit().remove(KEY_LOG).apply()

  private fun load(context: Context, installedVersionCode: Long): OtaReleaseLog {
    val text = prefs(context).getString(KEY_LOG, null) ?: return OtaReleaseLog()
    return try {
      OtaReleaseCodec.decode(text, context.packageName, installedVersionCode, Build.VERSION.SDK_INT) {
        Log.w(TAG, "damaged part of the release log dropped: ${it.javaClass.simpleName}")
      }
    } catch (e: JSONException) {
      Log.w(TAG, "release log unreadable; the wait starts again: ${e.javaClass.simpleName}")
      OtaReleaseLog()
    }
  }

  fun save(context: Context, log: OtaReleaseLog) =
      prefs(context).edit().putString(KEY_LOG, OtaReleaseCodec.encode(log)).apply()

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
