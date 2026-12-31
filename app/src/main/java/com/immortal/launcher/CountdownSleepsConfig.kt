/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/**
 * Whether the Countdown card on Home counts in sleeps. Off by default and per Portal. Kept in the countdowns' own file:
 * once the card has read its list, reading this never waits for the disk.
 */
internal object CountdownSleepsConfig {
  private const val KEY_ENABLED = "sleeps"

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(CountdownConfig.PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()

  /** Calls [changed] after each change; returns the unsubscribe. */
  fun observe(c: Context, changed: () -> Unit): () -> Unit =
      observeSettingsPreferenceChanges(prefs(c), setOf(KEY_ENABLED), changed)
}
