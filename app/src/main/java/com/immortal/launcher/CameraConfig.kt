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
 * Saved RTSP camera streams for the camera viewer (kitchen Portal showing the
 * driveway/door cam). Stored as a JSON array in SharedPrefs. URLs are plain
 * `rtsp://user:pass@host:554/path` strings, played by Android's built-in MediaPlayer
 * (which supports RTSP natively — no extra library or GMS needed). On the screen only as [CameraAddress] gives them.
 */
object CameraConfig {

  private const val PREFS = "immortal_cameras"
  private const val KEY = "cameras"
  private const val TAG = "CameraConfig"

  data class Camera(val id: Long, val name: String, val url: String) {
    /** For logs and error texts: the address may have a password in it. */
    override fun toString(): String = "Camera(id=$id)"
  }

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  /** Blocking storage API; Tools dispatches reads and mutations to its own IO worker. */
  @Synchronized
  fun load(context: Context): List<Camera> {
    val rows = SavedRows.read(prefs(context).getString(KEY, null), ::row).rows
        .filter { it.optString("url", "").isNotBlank() }
    val storedIds = rows.map(::storedId)
    // Reserve later rows too: repairing a duplicate must not take an existing camera's ID.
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
      Camera(id, o.optString("name", "Camera"), o.optString("url", ""))
    }
  }

  /** An entry without an address says no more than its name; it isn't dropped silently ([SavedRows.keepDamaged]). */
  private fun row(o: JSONObject): JSONObject? = o.takeIf { it.has("url") }

  private fun storedId(o: JSONObject): Long? {
    val id = o.optLong("id", Long.MIN_VALUE)
    // Distinct defaults detect missing/unconvertible IDs while retaining a real Long.MIN_VALUE.
    return if (id != Long.MIN_VALUE || o.optLong("id", Long.MAX_VALUE) == id) id else null
  }

  private fun nextId(id: Long): Long = if (id == Long.MAX_VALUE) Long.MIN_VALUE else id + 1

  private fun save(context: Context, cams: List<Camera>, removal: Boolean = false) {
    SavedRows.keepDamaged(prefs(context), KEY, TAG, ::row, removal)
    val arr = JSONArray()
    cams.forEach { c -> arr.put(JSONObject().put("id", c.id).put("name", c.name).put("url", c.url)) }
    prefs(context).edit().putString(KEY, arr.toString()).apply()
  }

  fun add(context: Context, name: String, url: String) {
    addAndLoad(context, name, url)
  }

  fun remove(context: Context, id: Long) {
    removeAndLoad(context, id)
  }

  /** The names as the lists show them, so a number that somebody has seen stays with its camera when another one goes. */
  private fun numbered(cameras: List<Camera>): List<Camera> {
    val labels = CameraAddress.labels(cameras)
    return cameras.map { it.copy(name = labels[it.id] ?: it.name) }
  }

  /** [name], or with the next free number when a camera has it already: "Camera", "Camera 2". */
  private fun freeName(name: String, taken: Set<String>): String =
      if (name !in taken) name else generateSequence(2) { it + 1 }.map { "$name $it" }.first { it !in taken }

  /** One locked read/modify/write, returning the snapshot without parsing the JSON again. */
  @Synchronized
  internal fun addAndLoad(context: Context, name: String, url: String): List<Camera> {
    val cameras = load(context)
    // Serialized rapid adds can still share a millisecond; lazy rows need distinct IDs.
    val ids = cameras.mapTo(HashSet()) { it.id }
    var id = System.currentTimeMillis()
    while (id in ids) id = nextId(id)
    val kept = numbered(cameras)
    val taken = (cameras + kept).mapTo(HashSet()) { it.name }
    val updated = kept + Camera(id, freeName(name.ifBlank { "Camera" }, taken), url.trim())
    save(context, updated)
    return updated
  }

  @Synchronized
  internal fun removeAndLoad(context: Context, id: Long): List<Camera> {
    val cameras = load(context)
    val updated = numbered(cameras).filterNot { it.id == id }
    save(context, updated, removal = updated.size < cameras.size)
    return updated
  }
}
