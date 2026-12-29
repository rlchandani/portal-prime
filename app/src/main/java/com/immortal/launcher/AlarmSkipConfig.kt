/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import kotlin.concurrent.thread

/** Settings › Alarms & Wake › Skip the next ring. Off by default and per Portal. Off, every alarm rings. */
internal object AlarmSkipConfig {
  internal const val PREFS = "immortal_alarm_skip_setting"
  private const val KEY_ENABLED = "enabled"
  private const val TAG = "ImmortalAlarm"

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  /** Unreadable counts as off, because then every alarm rings. */
  fun load(c: Context): Settings = runCatching { Settings(prefs(c).getBoolean(KEY_ENABLED, false)) }
      .onFailure { Log.w(TAG, "skip setting unreadable; every alarm rings", it) }.getOrDefault(Settings())

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()

  /** [changed] after every skip, undo or flip of the switch, until the returned function is called. */
  fun observe(c: Context, changed: () -> Unit): () -> Unit {
    val stopSwitch = observeSettingsPreferenceChanges(prefs(c), setOf(KEY_ENABLED), changed)
    val stopSkips = observeSettingsPreferenceChanges(
        c.getSharedPreferences(AlarmSkipStore.PREFS, Context.MODE_PRIVATE), setOf(AlarmSkipStore.KEY), changed)
    return { stopSwitch(); stopSkips() }
  }

  /** Switched off: no skip counts from here on, and each skipped alarm is armed again. Off the caller's thread. */
  fun settingsChanged(c: Context) {
    if (load(c).enabled) return
    val application = c.applicationContext
    thread(name = "hearthpane-end-skips") { AlarmScheduler.endSkips(application) }
  }
}
