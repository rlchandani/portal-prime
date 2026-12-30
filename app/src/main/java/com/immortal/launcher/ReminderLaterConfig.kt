/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/** Settings › Home Screen › Later buttons on a due reminder. Off by default and per Portal. */
internal object ReminderLaterConfig {
  internal const val PREFS = "immortal_reminder_later"
  private const val KEY_ENABLED = "enabled"

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()
}
