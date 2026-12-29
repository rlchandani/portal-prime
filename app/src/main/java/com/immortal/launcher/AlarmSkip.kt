/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.io.IOException
import java.util.Calendar
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * One ring of one repeating alarm that the household asked not to hear. It names the exact time [atMs] and counts only
 * while that is still the alarm's next ring ([isNext]); anything else (edited, off, passed, another clock or zone) and
 * the alarm rings. [spec] is the alarm's time and days when it was skipped. [elapsedAtMs] is [atMs] on the steady clock
 * of [boot], so a time that has passed stays passed when the clock is put back. [setAtMs] is when that was measured.
 * Immutable and pure; when in doubt it rings.
 */
internal data class AlarmSkip(val id: Int, val atMs: Long, val spec: String, val elapsedAtMs: Long,
    val elapsedSetMs: Long, val boot: Int, val setAtMs: Long) {

  /** Why a skip was refused. [CHANGED]: the alarm or its next ring is not the one the household was looking at.
   *  [TOO_LATE]: its time came while the skip was being saved, so it rings. [SWITCHED_OFF]: [AlarmSkipConfig] is off. */
  enum class Refusal { ONE_TIME, OFF, CHANGED, TOO_LATE, SWITCHED_OFF }

  /** What an undo did. [RINGS]: the skipped ring is armed again. [TOO_LATE]: its time had passed. [NOT_SKIPPED]: no skip counted. */
  enum class Undone { RINGS, TOO_LATE, NOT_SKIPPED }

  sealed interface Outcome {
    /** [skippedMs] stays quiet; [nextMs] is armed already. */
    data class Skipped(val skippedMs: Long, val nextMs: Long?) : Outcome
    data class Refused(val why: Refusal) : Outcome
  }

  /** What to tell the household about [alarm]: the ring it skips, if any, and the next one it will hear. */
  data class Upcoming(val alarm: MoreAlarms.Alarm, val skippedMs: Long?, val nextMs: Long?) {
    /** The skip moved the next ring a week or more away, so its weekday alone could be taken for the skipped one. */
    fun needsDate(nowMs: Long, zone: TimeZone): Boolean {
      if (skippedMs == null || nextMs == null) return false
      val inAWeek = Calendar.getInstance(zone).apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, 7)
      }
      return nextMs >= inAWeek.timeInMillis
    }
  }

  /** True while [atMs] is exactly the next ring of [config], which is still on and unchanged. */
  fun isNext(config: AlarmConfig.Config, now: AlarmLedger.Moment, zone: TimeZone = TimeZone.getDefault()): Boolean =
      names(config) && !clockUnset(now) && !passed(now) && AlarmConfig.nextTrigger(config, calendar(now.wallMs, zone)) == atMs

  /** The clock isn't set yet after a power cut: [config] rings meanwhile, and the skip is judged once it is. */
  fun undecided(config: AlarmConfig.Config, now: AlarmLedger.Moment): Boolean = names(config) && clockUnset(now)

  private fun names(config: AlarmConfig.Config) =
      config.enabled && config.days.isNotEmpty() && spec == AlarmLedger.spec(config)

  /**
   * This boot can't have begun before the skip was saved in an earlier one. A clock that says so is wrong, and stays
   * wrong however long it runs, until it is set.
   */
  private fun clockUnset(now: AlarmLedger.Moment) =
      !sameBoot(now) && now.wallMs - now.elapsedMs < setAtMs - AlarmLedger.CLOCK_BEHIND_MS

  /** The same skip measured on the steady clock again after a boot or a clock change; itself when nothing moved. */
  fun anchored(now: AlarmLedger.Moment): AlarmSkip {
    val due = now.elapsedMs + (atMs - now.wallMs)
    if (sameBoot(now) && Math.abs(due - elapsedAtMs) <= ANCHOR_SLACK_MS) return this
    return copy(elapsedAtMs = due, elapsedSetMs = now.elapsedMs, boot = now.boot, setAtMs = now.wallMs)
  }

  private fun passed(now: AlarmLedger.Moment) = now.wallMs >= atMs || (sameBoot(now) && now.elapsedMs >= elapsedAtMs)

  private fun sameBoot(now: AlarmLedger.Moment) = boot == now.boot && now.elapsedMs >= elapsedSetMs

  companion object {
    private const val ANCHOR_SLACK_MS = 1_000L

    fun of(id: Int, config: AlarmConfig.Config, atMs: Long, now: AlarmLedger.Moment) = AlarmSkip(id, atMs,
        AlarmLedger.spec(config), now.elapsedMs + (atMs - now.wallMs), now.elapsedMs, now.boot, now.wallMs)

    /** Null when the ring at [atMs] of the alarm [shown] on screen may be skipped; [saved] is that alarm now. */
    fun refusal(saved: AlarmConfig.Config?, shown: AlarmConfig.Config, atMs: Long, now: AlarmLedger.Moment,
        zone: TimeZone = TimeZone.getDefault()): Refusal? = when {
      saved != shown -> Refusal.CHANGED
      !shown.enabled -> Refusal.OFF
      shown.days.isEmpty() -> Refusal.ONE_TIME
      AlarmConfig.nextTrigger(shown, calendar(now.wallMs, zone)) != atMs -> Refusal.CHANGED
      else -> null
    }

    /** The next ring of [config] that will be heard. Without a [skip] that still counts this is its plain next time. */
    fun nextRing(config: AlarmConfig.Config, skip: AlarmSkip?, now: AlarmLedger.Moment,
        zone: TimeZone = TimeZone.getDefault()): Long? {
      val plain = AlarmConfig.nextTrigger(config, calendar(now.wallMs, zone))
      if (skip == null || !skip.isNext(config, now, zone)) return plain
      return AlarmConfig.nextTrigger(config, calendar(skip.atMs, zone)) ?: plain
    }

    fun upcoming(alarm: MoreAlarms.Alarm, skip: AlarmSkip?, now: AlarmLedger.Moment,
        zone: TimeZone = TimeZone.getDefault()) = Upcoming(alarm,
        skippedMs = skip?.takeIf { it.isNext(alarm.config, now, zone) }?.atMs,
        nextMs = nextRing(alarm.config, skip, now, zone))

    /** [alarm] with nothing skipped. */
    fun plain(alarm: MoreAlarms.Alarm, nowMs: Long, zone: TimeZone = TimeZone.getDefault()) =
        Upcoming(alarm, null, AlarmConfig.nextTrigger(alarm.config, calendar(nowMs, zone)))

    private fun calendar(ms: Long, zone: TimeZone) = Calendar.getInstance(zone).apply { timeInMillis = ms }
  }
}

/** The disk refused to forget a skip. The alarm is armed and rings, but a restart before the disk works may skip it again. */
internal class SkipNotForgottenException(cause: Throwable) :
    IOException("the alarm will ring, but a restart may skip it again", cause)

/**
 * The skips on disk, at most one per alarm. Unreadable means none, so every alarm rings. Its lock is taken after an
 * alarm's own ([AlarmConfig.lock] or [AlarmScheduler.moreLock]) and no other lock is taken under it.
 */
internal object AlarmSkipStore {
  internal const val PREFS = "immortal_alarm_skips"
  internal const val KEY = "skips"
  private const val TAG = "ImmortalAlarm"
  private val lock = Any()
  /** The file whose last write was refused: memory is right, the disk isn't. */
  private var unwritten: SharedPreferences? = null

  fun load(context: Context): Map<Int, AlarmSkip> = synchronized(lock) {
    runCatching { AlarmSkipCodec.decode(prefs(context).getString(KEY, null)) }
        .onFailure { Log.w(TAG, "alarm skips unreadable; every alarm rings", it) }.getOrDefault(emptyMap())
  }

  /** On the disk when it returns; else unchanged, with an [AlarmNotSavedException]. */
  fun save(context: Context, skip: AlarmSkip): Unit = synchronized(lock) {
    val next = load(context) + (skip.id to skip)
    prefs(context).saveAlarm { putString(KEY, AlarmSkipCodec.encode(next.values)) }
    unwritten = null
  }

  /**
   * Forgets [id]'s skip. Unlike [save], a refusal ([AlarmNotSavedException]) leaves it forgotten in memory, so the ring
   * comes back. [retry] writes it later. After a restart before that, only the ledger can tell that the copy left on the
   * disk is stale; if the disk refused the ledger too, the ring is skipped again.
   */
  fun remove(context: Context, id: Int): Unit = synchronized(lock) { write(context, load(context) - id) }

  /**
   * The scheduler's own upkeep: [skip] measured again, or null once it no longer counts. A refusal is only logged,
   * because the alarm must be armed whatever the disk says.
   */
  fun settle(context: Context, id: Int, skip: AlarmSkip?) {
    synchronized(lock) {
      runCatching { write(context, load(context).let { if (skip == null) it - id else it + (id to skip) }) }
          .onFailure { Log.w(TAG, "alarm $id: skip not updated on the disk", it) }
    }
  }

  /** Writes what an earlier refusal kept off the disk; still refused, it is tried again at the next arming. */
  fun retry(context: Context) {
    synchronized(lock) {
      if (unwritten == null) return
      runCatching { if (prefs(context) === unwritten) write(context, load(context)) }
          .onFailure { Log.w(TAG, "skips still not updated on the disk", it) }
    }
  }

  private fun write(context: Context, skips: Map<Int, AlarmSkip>) {
    val prefs = prefs(context)
    val edit = prefs.edit()
    val change = if (skips.isEmpty()) edit.remove(KEY) else edit.putString(KEY, AlarmSkipCodec.encode(skips.values))
    val written = change.commit()
    unwritten = if (written) null else prefs
    if (!written) throw AlarmNotSavedException()
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Strict, unlike the other alarm codecs: one damaged entry throws, because a wrong skip is a missed alarm. */
internal object AlarmSkipCodec {
  fun encode(skips: Collection<AlarmSkip>): String = JSONArray().apply {
    skips.forEach { put(JSONObject().put("id", it.id).put("at", it.atMs).put("spec", it.spec)
        .put("elapsedAt", it.elapsedAtMs).put("elapsedSet", it.elapsedSetMs).put("boot", it.boot)
        .put("setAt", it.setAtMs)) }
  }.toString()

  fun decode(raw: String?): Map<Int, AlarmSkip> {
    if (raw == null) return emptyMap()
    val array = JSONArray(raw)
    val skips = (0 until array.length()).map { entry(array.getJSONObject(it)) }
    val byId = skips.associateBy { it.id }
    require(byId.size == skips.size) { "two skips for one alarm" }
    return byId
  }

  private fun entry(o: JSONObject): AlarmSkip {
    val id = o.getInt("id")
    require(id in MoreAlarms.MAIN_ID..MoreAlarms.MAX) { "no such alarm" }
    return AlarmSkip(id, o.getLong("at"), o.getString("spec"), o.getLong("elapsedAt"), o.getLong("elapsedSet"),
        o.getInt("boot"), o.getLong("setAt"))
  }
}
