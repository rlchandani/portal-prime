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
 * This Portal's alarm ledger for running timers. Household timers ([SharedTimers]) own the state
 * (paused, ringing, which room) and arm/disarm their countdown here; legacy entries from before
 * shared timers are adopted by [SharedTimers] on start.
 *
 * Several named kitchen timers running at once (pasta, oven, tea). Each is a chip
 * on the home screen; when one elapses it rings through the existing chime system
 * ([ChimePlayer]). Persisted as JSON in SharedPrefs and re-armed via [TimerScheduler]
 * so a running timer survives the launcher being killed or the device rebooting.
 *
 * The object monitor serializes every read/modify/write and its scheduling side effect
 * across Tools, legacy callers, receivers and startup. A caller's own UI lock is insufficient.
 */
object TimerConfig {

  private const val PREFS = "immortal_timers"
  private const val KEY = "timers"
  private const val TAG = "KitchenTimers"
  /** Armed for a change made since this start: measured by the clock as it was then, right or not. */
  private val measuredHere = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  fun startedHere(id: String?): Boolean = id != null && id in measuredHere

  /** A saved timer that ended longer ago than a ring lasts never rings. */
  internal fun longOver(timer: Timer, nowMillis: Long): Boolean =
      !startedHere(timer.id) && timer.endAtMillis <= nowMillis - SharedTimer.RING_TIMEOUT_MS

  /** One running (or just-elapsed) timer. [endAtMillis] is wall-clock RTC. */
  data class Timer(
      val id: String,
      val label: String,
      val durationMs: Long,
      val endAtMillis: Long,
  ) {
    val remainingMs: Long get() = endAtMillis - System.currentTimeMillis()
  }

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  /** Every timer that can be read; a damaged entry never costs the others. Only reads: Tools asks for this often. */
  @Synchronized fun load(context: Context): List<Timer> =
      SavedRows.read(prefs(context).getString(KEY, null), ::timer).rows

  private fun timer(o: JSONObject): Timer = Timer(
      id = o.getString("id"),
      label = o.optString("label", "Timer"),
      durationMs = o.optLong("dur", 0L),
      endAtMillis = o.getLong("end"),
  )

  private fun keepDamaged(context: Context, removal: Boolean = false) =
      SavedRows.keepDamaged(prefs(context), KEY, TAG, ::timer, removal)

  private fun save(context: Context, timers: List<Timer>, removal: Boolean = false) {
    keepDamaged(context, removal)
    val arr = JSONArray()
    timers.forEach { t ->
      arr.put(JSONObject().apply {
        put("id", t.id); put("label", t.label); put("dur", t.durationMs); put("end", t.endAtMillis)
      })
    }
    prefs(context).edit().putString(KEY, arr.toString()).apply()
  }

  /** Create + persist + schedule a new timer running [durationMs] from now. */
  @Synchronized fun add(context: Context, label: String, durationMs: Long): Timer {
    val t = Timer(
        id = System.currentTimeMillis().toString(36) + "-" + (0..9999).random(),
        label = label.ifBlank { "Timer" },
        durationMs = durationMs,
        endAtMillis = System.currentTimeMillis() + durationMs,
    )
    measuredHere += t.id
    save(context, load(context) + t)
    TimerScheduler.schedule(context, t)
    return t
  }

  /**
   * Persist + (re)schedule [timer] under its own id, replacing a saved one with that id. This is
   * how [SharedTimers] arms this Portal's alarm for a household timer (start, resume, +1 min).
   * [saved]: it was running before this start.
   */
  @Synchronized fun arm(context: Context, timer: Timer, saved: Boolean = false) {
    if (!saved) measuredHere += timer.id
    save(context, load(context).filterNot { it.id == timer.id } + timer)
    TimerScheduler.schedule(context, timer)
  }

  /** Disarm and forget [id] if it is saved; a no-op (no write) otherwise. */
  @Synchronized fun disarm(context: Context, id: String) {
    val existing = load(context)
    val timer = existing.firstOrNull { it.id == id } ?: return
    TimerScheduler.cancel(context, timer)
    save(context, existing.filterNot { it.id == id }, removal = true)
  }

  @Synchronized fun remove(context: Context, id: String) {
    val existing = load(context)
    val timer = existing.firstOrNull { it.id == id }
    timer?.let { TimerScheduler.cancel(context, it) }
    save(context, existing.filterNot { it.id == id }, removal = timer != null)
  }

  /** Claim an existing due timer once, before scheduling audio. A completed cancellation wins. */
  @Synchronized internal fun consumeDue(
      context: Context, id: String?, nowMillis: Long = System.currentTimeMillis(),
  ): Timer? {
    if (id.isNullOrBlank()) return null
    val timers = load(context)
    val due = timers.firstOrNull { it.id == id && it.endAtMillis <= nowMillis } ?: return null
    save(context, timers.filterNot { it.id == id })
    return due
  }

  /** Drop a fired/expired timer without touching its (already-spent) alarm. */
  @Synchronized fun forget(context: Context, id: String) {
    save(context, load(context).filterNot { it.id == id })
  }

  /** Boot drops missed timers. Process startup also re-arms due timers: it may be starting
   *  to deliver that very alarm, and the receiver must still be able to claim it once. One due longer ago than a
   *  ring lasts ([SharedTimer.RING_TIMEOUT_MS]) never rings: it may come from a list that couldn't be read before.
   *  Until the clock is [trusted] all are kept, and only those still to come are armed. */
  @Synchronized fun rearmAll(
      context: Context, dropExpired: Boolean = true, nowMillis: Long = SharedTimers.clock(),
      trusted: Boolean = !ClockTrust.waiting,
  ) {
    keepDamaged(context) // also when nothing is saved below, so the log tells of it from the first start on
    val timers = load(context)
    val lateMs = if (dropExpired) 0L else SharedTimer.RING_TIMEOUT_MS
    val (live, dead) = timers.partition { !trusted || startedHere(it.id) || it.endAtMillis > nowMillis - lateMs }
    if (dead.isNotEmpty()) {
      save(context, live)
      dead.forEach { TimerScheduler.cancel(context, it) }
    }
    live.filter { trusted || startedHere(it.id) || it.endAtMillis > nowMillis }.forEach { TimerScheduler.schedule(context, it) }
  }
}
