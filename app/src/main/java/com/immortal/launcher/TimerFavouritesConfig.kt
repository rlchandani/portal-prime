/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log

/**
 * Settings › Home Screen › Timers you use often: the switch (off by default, per Portal) and the named timers
 * started here. Names stay on this Portal and are only kept while the switch is on.
 */
internal object TimerFavouritesConfig {
  internal const val PREFS = "immortal_timer_favourites"
  internal const val KEY_USED = "used"
  private const val KEY_ENABLED = "enabled"
  private const val TAG = "HearthpaneTimers"
  private val lock = Any()

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  /** Switching off also forgets the names. */
  fun setEnabled(c: Context, on: Boolean) = synchronized(lock) {
    val edit = prefs(c).edit().putBoolean(KEY_ENABLED, on)
    if (!on) edit.remove(KEY_USED)
    edit.apply()
  }

  /** The chips to show; none while switched off. */
  fun chips(c: Context): List<TimerFavourite> = if (load(c).enabled) TimerFavourites.chips(used(c)) else emptyList()

  /** Somebody started this timer by hand on Home. */
  fun started(c: Context, name: String, durationMs: Long) = change(c) { TimerFavourites.started(it, name, durationMs) }

  fun remove(c: Context, favourite: TimerFavourite) = change(c) { TimerFavourites.removed(it, favourite) }

  private fun change(c: Context, next: (List<TimerFavourite>) -> List<TimerFavourite>) = synchronized(lock) {
    // Asked inside the lock: a start still under way must not bring a name back after switching off.
    if (!load(c).enabled) return@synchronized
    val before = used(c)
    val after = next(before)
    if (after != before) prefs(c).edit().putString(KEY_USED, TimerFavourites.encode(after)).apply()
  }

  /** Damaged data counts as none; the next start then begins a new list. The log never says what was in it. */
  private fun used(c: Context): List<TimerFavourite> = runCatching {
    prefs(c).getString(KEY_USED, null)?.let(TimerFavourites::decode).orEmpty()
  }.getOrElse {
    Log.w(TAG, "timers used often are unreadable: ${it.javaClass.simpleName}")
    emptyList()
  }
}
