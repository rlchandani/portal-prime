/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.util.Calendar
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * User-defined countdown events shown as chips on the home screen ("🎂 Birthday ·
 * 12 days"). Stored as a small JSON array in SharedPrefs. Events can repeat yearly
 * (birthdays, anniversaries — [year] == 0) or be one-off (a trip — a real year).
 */
object CountdownConfig {

  internal const val PREFS = "immortal_countdown"
  private const val KEY = "events"
  private const val TAG = "Countdowns"

  data class Event(
      val id: Long,
      val label: String,
      val emoji: String,
      val month: Int, // 1-12
      val day: Int, // 1-31
      val year: Int, // 0 = repeats yearly
  ) {
    /** Whole days from [now] until the next occurrence. 0 = today, negative is past
     * (only possible for one-off events that have already happened). */
    fun daysUntil(now: Calendar = Calendar.getInstance()): Int {
      CountdownDates.daysUntil(month, day, year, now)?.let { return it }
      // Preserve the original lenient display for invalid legacy records without rewriting
      // or deleting their stored dates. New Tools drafts use strict save validation.
      val today = atMidnight(now)
      val target = atMidnight(now).apply {
        set(Calendar.MONTH, month - 1)
        set(Calendar.DAY_OF_MONTH, day)
        if (year > 0) set(Calendar.YEAR, year)
      }
      if (year == 0 && target.before(today)) target.add(Calendar.YEAR, 1)
      // Rounded: a span between two local midnights is 23 or 25 h across a DST change.
      return Math.round((target.timeInMillis - today.timeInMillis).toDouble() / DAY_MS).toInt()
    }

    /** "today", "tomorrow", "in N days", or "N days ago". */
    fun phrase(now: Calendar = Calendar.getInstance()): String =
        when (val d = daysUntil(now)) {
          0 -> "today"
          1 -> "tomorrow"
          -1 -> "yesterday"
          else -> if (d > 0) "in $d days" else "${-d} days ago"
        }
  }

  private const val DAY_MS = 24L * 60 * 60 * 1000

  private fun atMidnight(c: Calendar): Calendar =
      (c.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
      }

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  /** A saved countdown. [unread]: its month or day, as saved, when that can't be read; [event] then has a stand-in. */
  private class Row(val event: Event, val unread: Map<String, Any?> = emptyMap())

  fun load(context: Context): List<Event> = read(context).orEmpty().map { it.event }

  /** [load] without the entries whose month or day can't be read: their stand-in, 1 January, is nobody's date. */
  internal fun loadDated(context: Context): List<Event> = readSaved(context)?.dated.orEmpty()

  /** [dated] as [loadDated]; [unreadable]: how many more are saved that can't be read, or whose date can't. */
  internal class Saved(val dated: List<Event>, val unreadable: Int)

  /** As [loadDated], but null when the list as a whole can't be read, for an answer that mustn't call that "none". */
  internal fun readSaved(context: Context): Saved? {
    var skipped = 0
    val rows = read(context) { skipped = it } ?: return null
    val dated = rows.filter { it.unread.isEmpty() }.map { it.event }
    return Saved(dated, unreadable = skipped + rows.size - dated.size)
  }

  /**
   * The saved countdowns, or null when the list as a whole can't be read; a caller must not save over that. A damaged
   * entry is left out and the others stay; [onSkipped] hears how many. The log never has what was saved.
   */
  private fun read(context: Context, onSkipped: (Int) -> Unit = {}): List<Row>? {
    val raw = prefs(context).getString(KEY, null)
    if (raw.isNullOrBlank()) return emptyList()
    return try {
      val arr = JSONArray(raw)
      val rows = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
      if (rows.size < arr.length()) {
        onSkipped(arr.length() - rows.size)
        Log.w(TAG, "skipped ${arr.length() - rows.size} damaged of ${arr.length()} saved countdowns")
      }
      // Two distinct fallbacks distinguish missing/invalid IDs while preserving optLong's
      // existing coercion, including valid IDs at either Long extreme.
      val savedIds = rows.map { row ->
        val low = row.optLong("id", Long.MIN_VALUE)
        val high = row.optLong("id", Long.MAX_VALUE)
        if (low == high) low else null
      }
      // Reserve every saved ID before repairing earlier rows, so a later valid event wins
      // over a generated repair. Preserve the first occurrence of a duplicate saved ID.
      val reserved = savedIds.filterNotNull().toHashSet()
      val used = HashSet<Long>()
      var nextRepair = Long.MIN_VALUE
      rows.mapIndexed { index, o ->
        val saved = savedIds[index]
        val id = if (saved != null && used.add(saved)) saved else {
          while (nextRepair in reserved || nextRepair in used) nextRepair++
          nextRepair.also { used.add(it); nextRepair++ }
        }
        val event = Event(
            id = id,
            label = o.optString("label", "Event"),
            emoji = o.optString("emoji", "📅"),
            month = o.optInt("month", 1),
            day = o.optInt("day", 1),
            year = o.optInt("year", 0),
        )
        Row(event, listOf("month", "day").filter { o.optInt(it, 0) != o.optInt(it, 1) }.associateWith { o.opt(it) })
      }
    } catch (e: JSONException) {
      // Not the message: it quotes the saved text.
      Log.w(TAG, "the saved countdowns can't be read (${e.javaClass.simpleName})")
      null
    }
  }

  /** Calls [changed] after each save; returns the unsubscribe. */
  internal fun observe(context: Context, changed: () -> Unit): () -> Unit =
      observeSettingsPreferenceChanges(prefs(context), setOf(KEY), changed)

  /** Soonest first; one-off events that are over come last, the latest of them first. */
  fun loadSorted(context: Context): List<Event> = sorted(load(context))

  /** Pure. */
  internal fun sorted(events: List<Event>, now: Calendar = Calendar.getInstance()): List<Event> =
      events.map { it to it.daysUntil(now) }
          .sortedWith(compareBy({ (_, days) -> days < 0 }, { (_, days) -> kotlin.math.abs(days) }))
          .map { it.first }

  private fun save(context: Context, rows: List<Row>) {
    val arr = JSONArray()
    rows.forEach { row ->
      val e = row.event
      // An unread month or day goes back as it was: the stand-in must not become its date. (put with null leaves it out.)
      fun saved(key: String, value: Int): Any? = if (key in row.unread) row.unread[key] else value
      arr.put(
          JSONObject()
              .put("id", e.id)
              .put("label", e.label)
              .put("emoji", e.emoji)
              .put("month", saved("month", e.month))
              .put("day", saved("day", e.day))
              .put("year", e.year))
    }
    prefs(context).edit().putString(KEY, arr.toString()).apply()
  }

  /** Tools IO and Settings UI share this read/modify/write boundary. */
  @Synchronized
  internal fun add(context: Context, label: String, emoji: String, month: Int, day: Int, year: Int): CountdownSave {
    val all = read(context) ?: return CountdownSave.UNREADABLE
    val e = Event(System.currentTimeMillis(), label.ifBlank { "Event" }, emoji,
        month.coerceIn(1, 12), day.coerceIn(1, 31), if (year < 0) 0 else year)
    save(context, all + Row(e))
    return CountdownSave.SAVED
  }

  /**
   * Saves [wanted] over the countdown that was [opened], under its id and in its place. The list is read at this moment:
   * when that countdown is gone, or is no longer as it was opened, nothing is saved.
   */
  @Synchronized
  internal fun change(context: Context, opened: Event, wanted: Event): CountdownSave {
    val all = read(context) ?: return CountdownSave.UNREADABLE
    val row = all.firstOrNull { it.event.id == opened.id } ?: return CountdownSave.GONE
    val now = row.event
    val next = wanted.copy(id = opened.id)
    // Already as wanted: the same save a second time, e.g. after the screen was turned while saving.
    // Not when its date was unread: saving then makes 1 January, as shown, its real date.
    if (now == next && row.unread.isEmpty()) return CountdownSave.SAVED
    if (now != opened) return CountdownSave.CHANGED
    save(context, all.map { if (it.event.id == opened.id) Row(next) else it })
    return CountdownSave.SAVED
  }

  @Synchronized
  internal fun remove(context: Context, id: Long): CountdownSave {
    val all = read(context) ?: return CountdownSave.UNREADABLE
    save(context, all.filterNot { it.event.id == id })
    return CountdownSave.SAVED
  }
}
