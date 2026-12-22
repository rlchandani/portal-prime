/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context

/**
 * This Portal's own "Hey Jarvis" switch: the one value that lets a wake engine have the microphone. A person's Off
 * wins over every engine choice, [WakeEngineChoice] only picks the engine, and the operator's `wake_engine off` still
 * stops everything. Never synced, never carried by a backup, and only someone at the Portal can turn it on
 * ([com.immortal.launcher.settings.JarvisSettings]).
 *
 * It replaces the household value `wake_on_screens`, which nothing reads any more. [migrate] runs once per Portal,
 * before anything can change the engine: a Portal already on the livekit engine (the owner's one listening Portal)
 * starts On and every other Portal starts Off, whatever the household value said.
 */
internal object WakeHere {
  /** Kept out of backups ([com.immortal.launcher.FleetBackupArchive.NEVER_PREFS]): a restore can't open a microphone. */
  const val PREFS = "hearthpane_wake_here"
  private const val KEY = "on"

  /** The value a Portal starts with, from the engine it was running. Pure; the household value plays no part. */
  fun initial(engine: String?): Boolean = engine == WakeEngineChoice.LIVEKIT

  /** Reads only: before [migrate] has stored the value this answers what it would store. */
  fun isOn(context: Context): Boolean {
    val p = prefs(context)
    return if (p.contains(KEY)) p.getBoolean(KEY, false) else initial(WakeEngineChoice.choice(context))
  }

  /** Settles the value for good, so a later engine choice can never turn the microphone on. Idempotent. */
  @Synchronized
  fun migrate(context: Context) {
    val p = prefs(context)
    if (!p.contains(KEY)) p.edit().putBoolean(KEY, initial(WakeEngineChoice.choice(context))).commit()
  }

  @Synchronized
  fun set(context: Context, on: Boolean) {
    prefs(context).edit().putBoolean(KEY, on).apply()
  }

  /** Whether any wake code may use the microphone or open Jarvis: the person's switch, then the operator's. */
  fun allowed(context: Context): Boolean = isOn(context) && !WakeEngineChoice.off(context)

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
