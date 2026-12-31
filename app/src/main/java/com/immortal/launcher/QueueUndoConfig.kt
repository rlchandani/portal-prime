/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/** "Removed · Undo" after "Remove from queue" in Music. Off by default and per Portal. */
internal object QueueUndoConfig {
  private const val PREFS = "immortal_queue_undo"
  private const val KEY_ENABLED = "enabled"

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()
}
