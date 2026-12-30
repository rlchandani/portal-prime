/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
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
  /** Which power-on it is ([boot], null if Android doesn't say) and how far the clock is from the time since then. */
  data class PowerOn(val boot: Int?, val offsetMs: Long) {
    /** The same power-on as [then], and the clock was set back since. */
    fun setBackSince(then: PowerOn): Boolean =
        boot != null && boot == then.boot && offsetMs < then.offsetMs - HouseholdMessage.MAX_SKEW_MS
  }

  /**
   * [timer] as it ran; [by] is this Portal, which settles it alone. [at]: when its end was last found. [seen]: somebody
   * tapped OK.
   */
  data class Ended(val timer: SharedTimer, val by: String, val at: PowerOn, val seen: Boolean = false) {
    val id: String get() = timer.id
    val name: String get() = timer.name
    val endAtMs: Long get() = timer.endAtMs
    val seq: Long get() = timer.seq
    fun isOf(t: SharedTimer): Boolean = id == t.id && seq == t.seq
  }

  /** [sinceElapsedMs]: when this Portal started, or its clock was set after that. */
  data class Known(val timers: List<Ended>, val sinceElapsedMs: Long)

  /** An older one is no news, for example on a Portal that was put away. */
  const val SHOWN_MS = 12 * 60 * 60_000L
  /** The others get this long to say what became of it, the Wi-Fi to come up and the clock to be set. */
  const val WAIT_MS = 2 * 60_000L
  private const val MAX = 20
  private const val NO_BOOT = -1
  private const val PREFS = "immortal_ended_timers"
  private const val KEY = "timers"
  private val lock = Any()
  /** By id, the [SharedTimer.seq] of the last ring or change. In memory: from then on it isn't saved as it was either. */
  private val changes = ConcurrentHashMap<String, Long>()
  /** For what reads and writes the file. Injectable for tests. */
  @Volatile internal var background: (() -> Unit) -> Unit = { work -> thread(name = "timers-ended", isDaemon = true) { work() } }
  private val mutable = MutableStateFlow<Known?>(null)

  /** Null until this Portal's timers are restored. */
  val known: StateFlow<Known?> = mutable.asStateFlow()

  /** At a start: [due] are the saved timers that still ran and whose time has passed ([SharedTimerStartup.due]). */
  fun started(context: Context, due: List<SharedTimer>, self: String, elapsedMs: Long = SystemClock.elapsedRealtime()) =
      clockSet(context, due, self, emptySet(), elapsedMs)

  /** The start had a wrong clock: with the right one other timers are [due], and those with an id in [back] run again. */
  fun clockSet(context: Context, due: List<SharedTimer>, self: String, back: Set<String>,
      elapsedMs: Long = SystemClock.elapsedRealtime()) {
    synchronized(lock) {
      val saved = load(context)
      val at = powerOn(context, elapsedMs)
      val kept = saved.filterNot { it.id in back }.map { e -> if (due.any { e.isOf(it) }) e.copy(at = at) else e }
      val new = due.filter { t -> kept.none { it.isOf(t) } }.map { Ended(it, self, at) }
      val next = (kept + new).filterNot(::changedSince).takeLast(MAX)
      if (next != saved) save(context, next)
      mutable.value = Known(next, elapsedMs)
    }
  }

  /**
   * It rings in this room, so it did not end while this Portal was off, whatever becomes of the ring: one nobody answers
   * is settled here too. Or somebody changed it, here or in another room, and [timers] may forget that. Holds for a note
   * of its end that is made only after this. Returns at once.
   */
  fun changed(context: Context, timer: SharedTimer) {
    changes[timer.id] = timer.seq
    background {
      runCatching {
        synchronized(lock) {
          val saved = load(context)
          val next = saved.filterNot(::changedSince)
          if (next.size != saved.size) save(context, next)
          mutable.value = mutable.value?.let { known -> known.copy(timers = known.timers.filterNot(::changedSince)) }
        }
      }.onFailure { Log.w("HearthpaneTimers", "ended timers not cleaned", it) }
    }
  }

  private fun changedSince(e: Ended): Boolean = e.seq < (changes[e.id] ?: 0L)

  /** OK: [shown] stay known, or one that never rang would be found again at the next start. */
  fun seen(context: Context, shown: List<Ended>, nowMs: Long) {
    synchronized(lock) {
      val next = load(context).filter { nowMs - it.endAtMs < SHOWN_MS }
          .map { e -> if (shown.any { e.isOf(it.timer) }) e.copy(seen = true) else e }
      save(context, next)
      mutable.value = mutable.value?.copy(timers = next)
    }
  }

  fun saved(context: Context): List<Ended> = synchronized(lock) { load(context) }

  /**
   * Which of [ended] were ended here by a clock ahead of the time that was set back since ([at] is now): by the right
   * one, [nowMs], their time is still to come. Not an older note, whatever the clock says, nor a timer somebody changed.
   */
  fun endedTooEarly(ended: List<Ended>, timers: List<SharedTimer>, nowMs: Long, at: PowerOn): List<SharedTimer> = ended.filter { e ->
    e.endAtMs > nowMs && at.setBackSince(e.at) && !changedSince(e) && nobodyKnew(e, timers.firstOrNull { it.id == e.id })
  }.map { it.timer }.distinctBy { it.id }

  fun powerOn(context: Context, elapsedMs: Long = SystemClock.elapsedRealtime()): PowerOn {
    val boot = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, NO_BOOT) }.getOrDefault(NO_BOOT)
    return PowerOn(boot.takeIf { it != NO_BOOT }, SharedTimers.clock() - elapsedMs)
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
    SharedTimerWire.decodeStore(o.getString("t")).singleOrNull()?.let {
      val at = PowerOn(o.optInt("boot", NO_BOOT).takeIf { boot -> boot != NO_BOOT }, o.optLong("off"))
      Ended(it, o.getString("by"), at, o.optBoolean("seen"))
    }
  }.rows

  /** At once: the power may go again. */
  private fun save(context: Context, ended: List<Ended>) {
    val rows = JSONArray()
    ended.forEach {
      rows.put(JSONObject().put("t", SharedTimerWire.encodeStore(listOf(it.timer))).put("by", it.by).put("seen", it.seen)
          .put("boot", it.at.boot ?: NO_BOOT).put("off", it.at.offsetMs))
    }
    prefs(context).edit().putString(KEY, rows.toString()).commit()
  }
}
