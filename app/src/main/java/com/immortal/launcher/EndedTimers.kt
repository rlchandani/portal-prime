/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Household timers whose time came while this Portal was off, for a quiet line on Home ([EndedTimerBanner]). Only words:
 * nothing rings, nothing is sent, and the timers themselves stay as [SharedTimers] has them. What another Portal did
 * with one is read from there each time, so somebody's Stop takes the line away whenever it is heard.
 */
internal object EndedTimers {
  /** [timer] as it ran; [by] is this Portal, which settles it alone. [seen]: somebody tapped OK. */
  data class Ended(val timer: SharedTimer, val by: String, val seen: Boolean = false) {
    val id: String get() = timer.id
    val name: String get() = timer.name
    val endAtMs: Long get() = timer.endAtMs
    val seq: Long get() = timer.seq
  }

  /** [sinceElapsedMs]: when this Portal started, or its clock was set after that. */
  data class Known(val timers: List<Ended>, val sinceElapsedMs: Long)

  /** An older one is no news, for example on a Portal that was put away. */
  const val SHOWN_MS = 12 * 60 * 60_000L
  /** The others get this long to say what became of it, the Wi-Fi to come up and the clock to be set. */
  const val WAIT_MS = 2 * 60_000L
  private const val MAX = 20
  private const val PREFS = "immortal_ended_timers"
  private const val KEY = "timers"
  private val lock = Any()
  /** By id, the [SharedTimer.seq] with which it rang here. In memory: from then on it isn't saved as running either. */
  private val rang = ConcurrentHashMap<String, Long>()
  /** For what reads and writes the file. Injectable for tests. */
  @Volatile internal var background: (() -> Unit) -> Unit = { work -> thread(name = "timers-ended", isDaemon = true) { work() } }
  private val mutable = MutableStateFlow<Known?>(null)

  /** Null until this Portal's timers are restored. */
  val known: StateFlow<Known?> = mutable.asStateFlow()

  /** At a start: [due] are the saved timers that still ran and whose time has passed ([SharedTimerStartup.due]). */
  fun started(context: Context, due: List<SharedTimer>, self: String, elapsedMs: Long = SystemClock.elapsedRealtime()) =
      add(context, due, self, elapsedMs) { it }

  /** The start had a wrong clock: with the right one, [nowMs], other timers are [due] and one may not be over at all. */
  fun clockSet(context: Context, due: List<SharedTimer>, self: String, nowMs: Long, elapsedMs: Long = SystemClock.elapsedRealtime()) =
      add(context, due, self, elapsedMs) { saved -> saved.filter { it.endAtMs <= nowMs } }

  private fun add(context: Context, due: List<SharedTimer>, self: String, elapsedMs: Long, keep: (List<Ended>) -> List<Ended>) {
    synchronized(lock) {
      val saved = load(context)
      val kept = keep(saved)
      val new = due.filter { t -> kept.none { it.id == t.id && it.seq == t.seq } }.map { Ended(it, self) }
      val next = (kept + new).filterNot(::rangHere).takeLast(MAX)
      if (next != saved) save(context, next)
      mutable.value = Known(next, elapsedMs)
    }
  }

  /**
   * It rings in this room, so it did not end while this Portal was off, whatever becomes of the ring: one nobody answers
   * is settled here too. Holds for a note of its end that is made only after this. Returns at once.
   */
  fun rings(context: Context, ringing: SharedTimer) {
    rang[ringing.id] = ringing.seq
    background {
      runCatching {
        synchronized(lock) {
          val saved = load(context)
          val next = saved.filterNot(::rangHere)
          if (next.size != saved.size) save(context, next)
          mutable.value = mutable.value?.let { known -> known.copy(timers = known.timers.filterNot(::rangHere)) }
        }
      }.onFailure { Log.w("HearthpaneTimers", "ended timers not cleaned", it) }
    }
  }

  private fun rangHere(e: Ended): Boolean = e.seq < (rang[e.id] ?: 0L)

  /** OK: [shown] stay known, or one that never rang would be found again at the next start. */
  fun seen(context: Context, shown: List<Ended>, nowMs: Long) {
    synchronized(lock) {
      val next = load(context).filter { nowMs - it.endAtMs < SHOWN_MS }.map { if (it in shown) it.copy(seen = true) else it }
      save(context, next)
      mutable.value = mutable.value?.copy(timers = next)
    }
  }

  fun saved(context: Context): List<Ended> = synchronized(lock) { load(context) }

  /**
   * [timers] with those running again that were ended here by a clock ahead of the time: by the right one, [nowMs], their
   * time is still to come. Not one that somebody changed since.
   */
  fun putBack(ended: List<Ended>, timers: List<SharedTimer>, nowMs: Long): List<SharedTimer> {
    val back = ended.filter { e -> e.endAtMs > nowMs && nobodyKnew(e, timers.firstOrNull { it.id == e.id }) }.associate { it.id to it.timer }
    return timers.filterNot { it.id in back } + back.values
  }

  /** How much longer Home waits before it says anything. */
  fun waitMs(known: Known, elapsedMs: Long): Long = (WAIT_MS - (elapsedMs - known.sinceElapsedMs)).coerceIn(0L, WAIT_MS)

  /** What Home tells now, given this Portal's [timers]. */
  fun shown(ended: List<Ended>, timers: List<SharedTimer>, nowMs: Long): List<Ended> = ended.filter { e ->
    !e.seen && nowMs - e.endAtMs in 0L until SHOWN_MS && nobodyKnew(e, timers.firstOrNull { it.id == e.id })
  }

  /**
   * Nothing happened to it but its end here: settled by this Portal alone, or not even that, because its alarm was
   * dropped at boot. Ringing, stopped, paused or running on: some room knows of it. [now] is gone after a clock jump.
   */
  private fun nobodyKnew(e: Ended, now: SharedTimer?): Boolean {
    if (now == null) return true
    return when (now.state) {
      SharedTimerState.DONE -> now.settled && now.by == e.by && now.seq == e.seq + 2
      SharedTimerState.RUNNING -> now.seq == e.seq && now.endAtMs == e.endAtMs
      SharedTimerState.PAUSED, SharedTimerState.RINGING, SharedTimerState.CANCELLED -> false
    }
  }

  /** "Pasta ended at 6:12 PM while this Portal was off". With [guests] here no name is shown. [shown] isn't empty. */
  fun text(shown: List<Ended>, guests: Boolean, use24: Boolean, zone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault()): String {
    val one = shown.singleOrNull() ?: return "${shown.size} timers ended while this Portal was off"
    val name = if (guests || one.name == SharedTimer.DEFAULT_NAME) "A timer" else one.name
    return "$name ended at ${HouseholdClock.time(one.endAtMs, use24, zone, locale)} while this Portal was off"
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  private fun load(context: Context): List<Ended> = SavedRows.read(prefs(context).getString(KEY, null)) { o ->
    SharedTimerWire.decodeStore(o.getString("t")).singleOrNull()?.let { Ended(it, o.getString("by"), o.optBoolean("seen")) }
  }.rows

  /** At once: the power may go again. */
  private fun save(context: Context, ended: List<Ended>) {
    val rows = JSONArray()
    ended.forEach {
      rows.put(JSONObject().put("t", SharedTimerWire.encodeStore(listOf(it.timer))).put("by", it.by).put("seen", it.seen))
    }
    prefs(context).edit().putString(KEY, rows.toString()).commit()
  }
}
