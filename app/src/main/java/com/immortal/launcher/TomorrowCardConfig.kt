/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/** Settings › Home Screen › Tomorrow card in the evening. Off by default and per Portal. */
internal object TomorrowCardConfig {
  internal const val PREFS = "immortal_tomorrow_card"
  private const val KEY_ENABLED = "enabled"
  /** Not a setting: the local day ([BriefingPolicy.localDay]) whose evening the card was hidden for. */
  private const val KEY_HIDDEN_DAY = "hidden_day"
  private const val NONE = Long.MIN_VALUE

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()

  fun hiddenDay(c: Context): Long? = prefs(c).getLong(KEY_HIDDEN_DAY, NONE).takeIf { it != NONE }

  fun hideFor(c: Context, day: Long) = prefs(c).edit().putLong(KEY_HIDDEN_DAY, day).apply()
}
