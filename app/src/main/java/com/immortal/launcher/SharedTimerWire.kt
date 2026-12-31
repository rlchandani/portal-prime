/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONArray
import org.json.JSONObject

/**
 * [HouseholdBus] bodies for shared timers. Like follow-me, a running timer travels as the time
 * LEFT when it was sent (`rem`), never as a wall-clock deadline, so Portal clocks need not agree:
 * the receiver re-anchors it to its own clock on arrival.
 * - `timer_set` (started), `timer_update` (paused/resumed/+1 min/cancelled/stopped) and
 *   `timer_done` (rang here) all carry the full timer `{i, n, r, o, d, rem, s, q, by}`; receivers
 *   merge them the same way (dedupe by id, last writer wins by `q`), so a lost or reordered message
 *   is repaired by the next one. A ringing or ended timer also says how long ago that was (`age`, ms;
 *   absent from older Portals), so a Portal that comes back late neither rings past
 *   [SharedTimer.RING_TIMEOUT_MS] nor starts that time, or the memory of an ending, anew.
 * - `timer_ask` `{}`: a Portal that just started or got its network back asks the others to resend their live timers
 *   and recent endings ([SharedTimerMerge.toTell]).
 * - `timer_over` `{i, q}`: that timer rang out unanswered as version `q`, told to a room that still has it paused from
 *   before a resume it missed. It only takes such a paused copy away ([SharedTimerMerge.withoutMissedResume]). A type of
 *   its own, because everybody hears it: Portals that don't know it drop it unread, and no ring ends by it.
 * The bus already checks signature, freshness and replay; decoders still treat every field as untrusted.
 */
internal object SharedTimerWire {
  const val SET = "timer_set"
  const val UPDATE = "timer_update"
  const val DONE = "timer_done"
  const val ASK = "timer_ask"
  const val OVER = "timer_over"
  /** Messages that carry one timer. */
  val TIMER_TYPES = listOf(SET, UPDATE, DONE)

  /** New ids are 12 hex chars; kitchen timers adopted from before shared timers keep theirs. */
  private val ID = Regex("^[a-z0-9][a-z0-9-]{3,39}$")
  private const val MAX_SEQ = Long.MAX_VALUE / 2

  fun isId(text: String?): Boolean = text != null && ID.matches(text)

  fun encode(t: SharedTimer, nowMs: Long): JSONObject = JSONObject()
      .put("i", t.id).put("n", t.name).put("r", t.room).put("o", t.origin)
      .put("d", t.durationMs).put("rem", t.remaining(nowMs)).put("s", t.state.wire)
      .put("q", t.seq).put("by", t.by)
      .apply { if (maxAge(t.state) != null) put("age", (nowMs - t.changedAtMs).coerceAtLeast(0L)) }

  /** Up to when a ring or an ending still matters; null for the states that don't end by age. */
  private fun maxAge(state: SharedTimerState): Long? = when (state) {
    SharedTimerState.RINGING -> SharedTimer.RING_TIMEOUT_MS
    SharedTimerState.DONE, SharedTimerState.CANCELLED -> SharedTimer.TOMBSTONE_MS
    SharedTimerState.RUNNING, SharedTimerState.PAUSED -> null
  }

  /** A peer's timer re-anchored to this device's clock at [nowMs], or null when anything is off. */
  fun decode(b: JSONObject, nowMs: Long): SharedTimer? {
    val id = (b.opt("i") as? String)?.takeIf(::isId) ?: return null
    val name = DinnerWire.cleanName(b.opt("n") as? String) ?: return null
    val room = DinnerWire.cleanName(b.opt("r") as? String) ?: return null
    val origin = (b.opt("o") as? String)?.takeIf(::isOrigin) ?: return null
    val by = (b.opt("by") as? String)?.takeIf(::isOrigin) ?: return null
    val state = SharedTimerState.fromWire(b.opt("s") as? String) ?: return null
    val duration = number(b.opt("d"))?.takeIf { it in SharedTimer.MIN_DURATION_MS..SharedTimer.MAX_DURATION_MS } ?: return null
    val remaining = number(b.opt("rem"))?.takeIf { it in 0L..SharedTimer.MAX_DURATION_MS } ?: return null
    val seq = number(b.opt("q"))?.takeIf { it in 1L..MAX_SEQ } ?: return null
    val maxAge = maxAge(state)
    val age = if (maxAge != null && b.has("age")) {
      number(b.opt("age"))?.takeIf { it in 0L until maxAge } ?: return null
    } else 0L
    return SharedTimer(id, name, room, origin, duration,
        endAtMs = if (state == SharedTimerState.RUNNING) nowMs + remaining else 0L,
        remainingMs = if (state == SharedTimerState.PAUSED || state == SharedTimerState.RUNNING) remaining else 0L,
        state = state, seq = seq, by = by, changedAtMs = nowMs - age,
        // Older Portals also send the endings they only settled by themselves, and can't say so.
        settled = state == SharedTimerState.DONE && !b.has("age"))
  }

  /** Timer [id] is over since version [seq]; see [OVER]. */
  data class Over(val id: String, val seq: Long)

  fun encodeOver(ended: SharedTimer): JSONObject = JSONObject().put("i", ended.id).put("q", ended.seq)

  fun decodeOver(b: JSONObject): Over? {
    val id = (b.opt("i") as? String)?.takeIf(::isId) ?: return null
    return Over(id, number(b.opt("q"))?.takeIf { it in 1L..MAX_SEQ } ?: return null)
  }

  fun isOrigin(text: String?): Boolean = text == SharedTimer.PHONE_ORIGIN || DinnerWire.isDeviceId(text)

  /** The phone's view (`/remote/timers`): durations only, never this Portal's clock. */
  fun toRouteJson(t: SharedTimer, nowMs: Long, selfId: String?): JSONObject = JSONObject()
      .put("id", t.id).put("name", t.name).put("room", t.room)
      .put("durationMs", t.durationMs).put("remainingMs", t.remaining(nowMs))
      .put("state", t.state.wire).put("paused", t.paused).put("seq", t.seq)
      .put("startedHere", selfId != null && t.origin == selfId)

  // --- persistence (this device only: local clock fields included) ----------------------------

  fun encodeStore(timers: List<SharedTimer>): String = JSONArray().apply {
    timers.forEach { t ->
      put(JSONObject().put("i", t.id).put("n", t.name).put("r", t.room).put("o", t.origin)
          .put("d", t.durationMs).put("end", t.endAtMs).put("rem", t.remainingMs).put("s", t.state.wire)
          .put("q", t.seq).put("by", t.by).put("at", t.changedAtMs)
          .apply { if (t.state == SharedTimerState.DONE) put("z", t.settled) })
    }
  }.toString()

  /** Saved timers; see [readStore]. */
  fun decodeStore(raw: String?): List<SharedTimer> = readStore(raw).rows.distinctBy { it.id }

  /**
   * A damaged entry is left out whole, never filled in with defaults: other Portals would take a timer without its end
   * or its owner for a real change. Left out, it comes back from them, or from this Portal's armed alarm.
   */
  fun readStore(raw: String?): SavedRows.Read<SharedTimer> = SavedRows.read(raw) { o ->
    val id = o.getString("i").takeIf(::isId) ?: return@read null
    val state = SharedTimerState.fromWire(o.getString("s")) ?: return@read null
    val end = number(o.opt("end")) ?: return@read null
    if (state == SharedTimerState.RUNNING && end <= 0L) return@read null
    SharedTimer(id, o.getString("n").ifBlank { SharedTimer.DEFAULT_NAME }, o.getString("r"), o.getString("o"),
        durationMs = number(o.opt("d")) ?: return@read null, endAtMs = end,
        remainingMs = number(o.opt("rem")) ?: return@read null, state = state,
        seq = number(o.opt("q"))?.takeIf { it in 1L..MAX_SEQ } ?: return@read null, by = o.getString("by"),
        changedAtMs = number(o.opt("at")) ?: return@read null,
        settled = state == SharedTimerState.DONE && o.optBoolean("z", true)) // saved by an older version: unknown
  }

  /** Whole numbers only (org.json yields Int/Long for them); fractions and strings are junk. */
  private fun number(raw: Any?): Long? = when (raw) {
    is Int -> raw.toLong()
    is Long -> raw
    else -> null
  }
}
