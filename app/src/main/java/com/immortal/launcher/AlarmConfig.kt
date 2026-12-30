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
import java.util.Calendar

/**
 * A single wake-up alarm. At the set time on the chosen days a full-screen ringing screen
 * appears with a chime, over the lock screen, until dismissed or snoozed. Persisted in
 * SharedPrefs and re-armed by [ImmortalApp] / [BootReceiver].
 */
object AlarmConfig {

  internal const val PREFS = "immortal_alarm"
  private const val TAG = "ImmortalAlarm"

  /**
   * Held for every write here and while [AlarmScheduler] reads and arms the main alarm. Alarm locks are taken in this
   * order only: this one or [AlarmScheduler.moreLock] (never both), then [MoreAlarms]' own, then [AlarmLedgerStore]'s.
   * Never held while a sound starts, a screen opens or anything is waited for except a settings write.
   */
  internal val lock = Any()

  data class Config(
      val enabled: Boolean,
      val hour: Int,
      val minute: Int,
      val label: String,
      /** Sun-Sat; if empty the alarm is treated as one-shot (next occurrence). */
      val days: Set<Int>, // Calendar.SUNDAY..Calendar.SATURDAY
  )

  fun load(context: Context): Config {
    val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val days = p.getStringSet("days", null)?.mapNotNull { it.toIntOrNull() }?.toSet() ?: emptySet()
    return Config(
        enabled = p.getBoolean("enabled", false) && !AlarmLedgerStore.keptOff(context, MoreAlarms.MAIN_ID),
        hour = p.getInt("hour", 7),
        minute = p.getInt("minute", 0),
        label = p.getString("label", "Alarm") ?: "Alarm",
        days = days,
    )
  }

  /** [load] for a screen: settings that can't be opened show as off instead of closing the app. Never arm or save from it. */
  internal fun loadForScreen(context: Context): Config = runCatching { load(context) }
      .onFailure { Log.w(TAG, "the main alarm can't be shown", it) }
      .getOrDefault(Config(enabled = false, hour = 7, minute = 0, label = "Alarm", days = emptySet()))

  /**
   * Whether the saved alarm can't be told: reading fails, or nothing says on or off. Android gives an empty file for a
   * damaged one, and every save that turns the alarm on or off writes "enabled". Also true before the first such save.
   */
  internal fun unreadable(context: Context): Boolean =
      runCatching { load(context); !prefs(context).contains("enabled") }.getOrDefault(true)

  /** [unreadable], and saving over it could lose the alarm. Only turning it off, or [repair], may then write. */
  internal fun wouldLose(context: Context): Boolean = runCatching {
    load(context)
    val p = prefs(context)
    !p.contains("enabled") &&
        alarmsAtStake(context, PREFS, MoreAlarms.MAIN_ID..MoreAlarms.MAIN_ID, readsEmpty = p.all.isEmpty())
  }.getOrDefault(true)

  /**
   * Saves [c] in place of a damaged alarm. False, and nothing written, when anything at all is saved (that counts) or
   * without [AlarmRepairProof].
   * Settings that can't be opened throw; a disk that refuses leaves them as they were, with an [AlarmNotSavedException].
   */
  internal fun repair(context: Context, c: Config): Boolean = synchronized(lock) {
    val damaged = prefs(context).all.isEmpty() &&
        AlarmRepairProof.holds(context, PREFS, MoreAlarms.MAIN_ID..MoreAlarms.MAIN_ID)
    if (damaged) write(context, always = true, turnsOn = c.enabled) { putAll(c) }
    damaged
  }

  fun save(context: Context, c: Config) = write(context, turnsOn = c.enabled) { putAll(c) }

  private fun SharedPreferences.Editor.putAll(c: Config) {
    putBoolean("enabled", c.enabled)
    putInt("hour", c.hour)
    putInt("minute", c.minute)
    putString("label", c.label)
    putStringSet("days", c.days.map { it.toString() }.toSet())
  }

  // Per-field setters for the registry: clamping, side-effect-free, (Context, value) signature.
  // The `days` Set<Int> has no scalar setter — it's managed by a bespoke day-picker
  // (the registry models scalars, not sets).

  /** Off also silences an alarm that can't be read. */
  fun setEnabled(c: Context, on: Boolean) = write(c, always = !on, turnsOn = on) { putBoolean("enabled", on) }

  /** Turns the alarm off only while it is still [rang]: one saved again meanwhile has yet to ring. */
  internal fun turnOffIfStill(context: Context, rang: Config): Unit = synchronized(lock) {
    if (load(context) == rang) setEnabled(context, false)
  }

  fun setHour(c: Context, h: Int) = write(c) { putInt("hour", h.coerceIn(0, 23)) }

  fun setMinute(c: Context, m: Int) = write(c) { putInt("minute", m.coerceIn(0, 59)) }

  /** Save the validated time pair together without replaying other alarm fields. */
  fun setTime(c: Context, hour: Int, minute: Int) {
    require(hour in 0..23) { "Hour must be between 0 and 23" }
    require(minute in 0..59) { "Minute must be between 0 and 59" }
    write(c) { putInt("hour", hour); putInt("minute", minute) }
  }

  fun setLabel(c: Context, label: String) = write(c) { putString("label", label) }

  fun setDays(c: Context, days: Set<Int>) = write(c) { putStringSet("days", days.map { it.toString() }.toSet()) }

  /**
   * On the disk when it returns; else unchanged, with an [AlarmNotSavedException], or an [AlarmsUnreadableException] when
   * that [wouldLose] the alarm and not [always]. [turnsOn] ends [AlarmLedger.keptOff], and first: cut off in between, the
   * alarm rings.
   */
  private fun write(c: Context, always: Boolean = false, turnsOn: Boolean = false,
      change: SharedPreferences.Editor.() -> Unit): Unit = synchronized(lock) {
    if (!always && wouldLose(c)) throw AlarmsUnreadableException()
    val store = prefs(c)
    val wasKeptOff = turnsOn && AlarmLedgerStore.keptOff(c, MoreAlarms.MAIN_ID)
    if (wasKeptOff) AlarmLedgerStore.edit(c) { it.turnedOn(MoreAlarms.MAIN_ID) }
    try {
      store.saveAlarm(change)
    } catch (e: AlarmNotSavedException) {
      if (wasKeptOff) AlarmLedgerStore.edit(c) { it.turnedOff(MoreAlarms.MAIN_ID) }
      throw e
    }
  }

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  /**
   * Observe only this editor's saved fields; disposal retains and unregisters its listener. Settings that can't be
   * opened are not observed.
   */
  internal fun observeSnapshot(context: Context, changed: () -> Unit): () -> Unit {
    val store = runCatching { prefs(context) }
        .onFailure { Log.w(TAG, "the main alarm can't be observed", it) }.getOrNull() ?: return {}
    return observeSettingsPreferenceChanges(store, setOf("enabled", "hour", "minute", "label", "days"), changed)
  }

  /** Next fire time (epoch millis) at/after now for [c], or null if disabled. Pure +
   * testable: pass [from] to compute deterministically. */
  fun nextTrigger(c: Config, from: Calendar = Calendar.getInstance()): Long? =
      nextLocalAlarmTrigger(c.enabled, c.hour, c.minute, c.days, from)
}
