/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences

/**
 * The one clock format every Home Control time uses ([ccTime]), from Display & Brightness > Time format.
 * [ControlCenter] calls [follow] whenever a screen or a phone starts looking; after that one listener keeps it.
 * Texts already worked out for the current minute change with the next one.
 *
 * Not Compose state: the engine thread and the phone's requests read it too.
 */
internal object CcClock {
  @Volatile var use24 = false
  private var watched: SharedPreferences? = null
  /** Held here: SharedPreferences keeps listeners weakly. */
  private var stop: (() -> Unit)? = null

  @Synchronized
  fun follow(context: Context) {
    val app = context.applicationContext ?: context
    read(app)
    val prefs = runCatching { processPrefs(app, ImmortalSettings.PREFS) }.getOrNull() ?: return
    if (prefs === watched) return
    stop?.invoke()
    stop = observeSettingsPreferenceChanges(prefs, setOf("clock_format")) { read(app) }
    watched = prefs
  }

  /** A setting that can't be read keeps the format shown so far. */
  private fun read(app: Context) {
    runCatching { ImmortalSettings.use24HourClock(app) }.onSuccess { use24 = it }
  }
}
