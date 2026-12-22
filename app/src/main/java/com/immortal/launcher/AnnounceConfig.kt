/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/** Settings › Sounds › Spoken announcements. Per Portal: a bedroom may want what the kitchen has off. */
internal object AnnounceConfig {
  private const val PREFS = "immortal_announce"
  private const val KEY_SPOKEN = "spoken"

  data class Settings(val spoken: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun load(c: Context) = Settings(spoken = prefs(c).getBoolean(KEY_SPOKEN, false))

  fun setSpoken(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_SPOKEN, on).apply()
}
