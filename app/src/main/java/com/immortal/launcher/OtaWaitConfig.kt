/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/**
 * How many days this Portal leaves a new release alone before it installs it by itself ([OtaReleaseWait]).
 * 0, the default, waits for nothing. Edited only through
 * [com.immortal.launcher.settings.UpdateSettings.domain], from Settings or the fleet's `/config`.
 */
internal object OtaWaitConfig {
  private const val PREFS = "hearthpane_update_wait"
  private const val KEY_DAYS = "days"
  /** The name in `/config`, the same as the registry's `domain.key`. */
  const val FLEET_KEY = "updates.waitDays"
  const val NO_WAIT = 0
  val CHOICES = listOf(NO_WAIT, 1, 3, 7)

  data class Settings(val days: Int = NO_WAIT)

  /** One of [CHOICES] written as a plain number, or null. */
  fun parse(value: String): Int? = CHOICES.firstOrNull { it.toString() == value }

  fun load(c: Context): Settings =
      Settings(prefs(c).getInt(KEY_DAYS, NO_WAIT).takeIf { it in CHOICES } ?: NO_WAIT)

  fun setDays(c: Context, value: String) {
    parse(value)?.let { prefs(c).edit().putInt(KEY_DAYS, it).apply() }
  }

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
