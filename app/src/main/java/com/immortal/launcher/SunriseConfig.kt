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

/**
 * Sunrise alarm / wake light. At the set time on the chosen days, the screen brightens
 * gradually from a deep ember to full daylight over [rampMinutes], optionally finishing
 * with a soft chime crescendo — turning a bedroom Portal into a wake light. Persisted in
 * SharedPrefs and re-armed by [ImmortalApp] / [BootReceiver].
 */
object SunriseConfig {

  private const val PREFS = "immortal_sunrise"
  private const val DEFAULT_RAMP = 20

  data class Config(
      val enabled: Boolean,
      val hour: Int,
      val minute: Int,
      val rampMinutes: Int,
      val chime: Boolean,
      /** Sun-Sat; if all false the alarm is treated as one-shot (next occurrence). */
      val days: Set<Int>, // Calendar.SUNDAY..Calendar.SATURDAY
  )

  fun load(context: Context): Config {
    val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val days = p.getStringSet("days", null)?.mapNotNull { it.toIntOrNull() }?.toSet() ?: defaultDays()
    return Config(
        enabled = p.getBoolean("enabled", false) && !AlarmLedgerStore.keptOff(context, WakeLightState.LEDGER_ID),
        hour = p.getInt("hour", 7),
        minute = p.getInt("minute", 0),
        rampMinutes = p.getInt("ramp", DEFAULT_RAMP),
        chime = p.getBoolean("chime", true),
        days = days,
    )
  }

  /** [load] for a screen: settings that can't be opened show as off instead of closing the app. Never arm or save from it. */
  internal fun loadForScreen(context: Context): Config = runCatching { load(context) }
      .onFailure { Log.w("ImmortalSunrise", "the sunrise light can't be shown", it) }
      .getOrDefault(Config(enabled = false, hour = 7, minute = 0, rampMinutes = DEFAULT_RAMP, chime = true, days = defaultDays()))

  /**
   * Whether the saved light can't be told, as [AlarmConfig.unreadable]: Android gives an empty file for a damaged one,
   * and turning the light on or off always writes "enabled". Also true before the first such save.
   */
  internal fun unreadable(context: Context): Boolean =
      runCatching { load(context); !prefs(context).contains("enabled") }.getOrDefault(true)

  /**
   * Whether the household turned off a light that was already delivered. One without days reads as off because it was
   * used up, and one that can't be read says nothing: neither counts.
   */
  internal fun turnedOff(context: Context): Boolean = AlarmLedgerStore.keptOff(context, WakeLightState.LEDGER_ID) ||
      (!unreadable(context) && runCatching { load(context).let { !it.enabled && it.days.isNotEmpty() } }.getOrDefault(false))

  /** Stands in for a delivered light whose settings can't be read: due now, with the ramp and chime of a new one. */
  internal fun unread(now: Calendar = Calendar.getInstance()) = Config(enabled = true, hour = now.get(Calendar.HOUR_OF_DAY),
      minute = now.get(Calendar.MINUTE), rampMinutes = DEFAULT_RAMP, chime = true, days = defaultDays())

  fun save(context: Context, c: Config) {
    if (c.enabled) turnedOn(context)
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putBoolean("enabled", c.enabled)
        .putInt("hour", c.hour)
        .putInt("minute", c.minute)
        .putInt("ramp", c.rampMinutes)
        .putBoolean("chime", c.chime)
        .putStringSet("days", c.days.map { it.toString() }.toSet())
        .apply()
  }

  // Per-field setters for the registry: clamping, side-effect-free, (Context, value) signature.
  // The `days` Set<Int> has no scalar setter — it's managed by the bespoke day-picker in
  // SunriseSettingsActivity (the registry models scalars, not sets).

  /** Off also puts out a light whose settings can't be opened; the ledger then keeps it off. */
  fun setEnabled(c: Context, on: Boolean) {
    try {
      val editor = prefs(c).edit().putBoolean("enabled", on)
      if (on) turnedOn(c)
      editor.apply()
    } catch (e: Exception) {
      if (on || SunriseScheduler.silenceUnreadable(c) != true) throw e
      Log.w("ImmortalSunrise", "the sunrise light is off, but its settings can't be opened to save that", e)
    }
  }

  /** Its own settings count again ([AlarmLedger.keptOff]); before they are written, so that in doubt it comes on. */
  private fun turnedOn(c: Context) {
    if (AlarmLedgerStore.keptOff(c, WakeLightState.LEDGER_ID))
      AlarmLedgerStore.edit(c) { it.turnedOn(WakeLightState.LEDGER_ID) }
  }

  fun setHour(c: Context, h: Int) =
      prefs(c).edit().putInt("hour", h.coerceIn(0, 23)).apply()

  fun setMinute(c: Context, m: Int) =
      prefs(c).edit().putInt("minute", m.coerceIn(0, 59)).apply()

  fun setRampMinutes(c: Context, m: Int) =
      prefs(c).edit().putInt("ramp", m.coerceIn(1, 60)).apply()

  fun setChime(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("chime", on).apply()

  fun setDays(c: Context, days: Set<Int>) =
      prefs(c).edit().putStringSet("days", days.map { it.toString() }.toSet()).apply()

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  private fun defaultDays(): Set<Int> =
      setOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY)

  /** Next fire time (epoch millis) at/after now for [c], or null if disabled. Pure +
   * testable: pass [from] to compute deterministically. */
  fun nextTrigger(c: Config, from: Calendar = Calendar.getInstance()): Long? =
      nextLocalAlarmTrigger(c.enabled, c.hour, c.minute, c.days, from)
}
