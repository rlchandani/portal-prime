/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/**
 * Every wake this Portal fired: when, which engine, what score. No audio and nothing said, only the moment — so the
 * openWakeWord trial on Family can be compared with Living's microWakeWord day by day (2026-12-05). Read and cleared
 * over the fleet: `POST /action {"action":"wake_stats"}` (`{"clear":true}` starts a fresh count). Portal-local.
 */
internal object WakeLog {
  data class Event(val atMs: Long, val engine: String, val score: Float)

  data class Summary(val total: Int, val byEngine: Map<String, Int>, val byDay: Map<String, Int>, val byHour: IntArray,
      val perWakingHour: Double)

  const val MAX_EVENTS = 500
  private const val PREFS = "hearthpane_wake_log"
  private const val KEY = "events"
  /** "Waking hours" for the rate, like the 2026-12-04 report (08–22 h). */
  private val WAKING = 8 until 22

  fun record(context: Context, event: Event) = synchronized(this) {
    val next = append(decode(prefs(context).getString(KEY, null)), event)
    prefs(context).edit().putString(KEY, encode(next)).apply()
  }

  fun events(context: Context): List<Event> = decode(prefs(context).getString(KEY, null))

  fun apply(context: Context, body: JSONObject, nowMs: Long = System.currentTimeMillis(),
      zone: TimeZone = TimeZone.getDefault()): JSONObject = synchronized(this) {
    if (body.optBoolean("clear")) prefs(context).edit().remove(KEY).apply()
    val events = events(context)
    val s = summarize(events, nowMs, zone)
    JSONObject()
        .put("total", s.total)
        .put("perWakingHour", s.perWakingHour)
        .put("byEngine", JSONObject(s.byEngine as Map<*, *>))
        .put("byDay", JSONObject(s.byDay as Map<*, *>))
        .put("byHour", JSONArray(s.byHour.toList()))
        .put("since", events.firstOrNull()?.atMs ?: JSONObject.NULL)
        .put("recent", JSONArray(events.takeLast(RECENT).map {
          JSONObject().put("at", it.atMs).put("engine", it.engine).put("score", it.score.toDouble())
        }))
  }

  // --- pure (unit-tested) -------------------------------------------------------------------------------------

  /** Oldest dropped past [MAX_EVENTS]. */
  fun append(events: List<Event>, event: Event): List<Event> = (events + event).takeLast(MAX_EVENTS)

  fun encode(events: List<Event>): String =
      JSONArray(events.map { JSONArray().put(it.atMs).put(it.engine).put(it.score.toDouble()) }).toString()

  fun decode(raw: String?): List<Event> {
    val arr = runCatching { JSONArray(raw ?: return emptyList()) }.getOrNull() ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
      val e = arr.optJSONArray(i) ?: return@mapNotNull null
      val at = e.optLong(0, -1L).takeIf { it > 0 } ?: return@mapNotNull null
      val engine = e.optString(1).takeIf { it.isNotBlank() } ?: return@mapNotNull null
      Event(at, engine, e.optDouble(2, 0.0).toFloat())
    }
  }

  /** Counts per engine, local day and hour, and the rate per waking hour since the first event (at least one hour). */
  fun summarize(events: List<Event>, nowMs: Long, zone: TimeZone): Summary {
    val byHour = IntArray(HOURS)
    val byDay = linkedMapOf<String, Int>()
    val cal = Calendar.getInstance(zone)
    events.forEach { e ->
      cal.timeInMillis = e.atMs
      byHour[cal.get(Calendar.HOUR_OF_DAY)]++
      val day = "%04d-%02d-%02d".format(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
      byDay[day] = (byDay[day] ?: 0) + 1
    }
    val first = events.minOfOrNull { it.atMs }
    val wakingHours = if (first == null) 0.0 else wakingHoursBetween(first, nowMs, zone).coerceAtLeast(1.0)
    val waking = events.count { cal.timeInMillis = it.atMs; cal.get(Calendar.HOUR_OF_DAY) in WAKING }
    return Summary(events.size, events.groupingBy { it.engine }.eachCount(), byDay, byHour,
        if (wakingHours == 0.0) 0.0 else Math.round(waking / wakingHours * 100) / 100.0)
  }

  /** Hours inside 08–22 h between two instants (counted per started hour). */
  fun wakingHoursBetween(fromMs: Long, toMs: Long, zone: TimeZone): Double {
    if (toMs <= fromMs) return 0.0
    val cal = Calendar.getInstance(zone).apply { timeInMillis = fromMs }
    var hours = 0
    var t = fromMs
    while (t < toMs) {
      cal.timeInMillis = t
      if (cal.get(Calendar.HOUR_OF_DAY) in WAKING) hours++
      t += HOUR_MS
    }
    return hours.toDouble()
  }

  private const val HOURS = 24
  private const val HOUR_MS = 3_600_000L
  private const val RECENT = 40

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
