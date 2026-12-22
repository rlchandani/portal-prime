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

  /** The switch as it is really known. Everything but [ON] keeps the microphone closed. */
  enum class State(/** Why it is off although nobody switched it off, for the Settings row and the fleet status. */ val problem: String?) {
    ON(null),
    OFF(null),
    /** The stored switch was lost ([WakeHereCopy]). */
    SWITCH_LOST("this Portal's saved “Hey Jarvis” switch couldn't be read"),
    /** The engine choice can't be read, so an operator's off could be in it. */
    ENGINE_UNKNOWN("this Portal's saved wake engine couldn't be read"),
  }

  fun state(context: Context): State {
    val stored = stored(context)
    return when {
      stored == false -> State.OFF
      stored == null && lost(context) -> if (survives(context)) State.ON else State.SWITCH_LOST
      !WakeEngineChoice.known(context) -> State.ENGINE_UNKNOWN
      stored == true || initial(WakeEngineChoice.choice(context)) -> State.ON
      else -> State.OFF
    }
  }

  /** Reads only: before [migrate] has stored the value this answers what it would store. */
  fun isOn(context: Context): Boolean = state(context) == State.ON

  /**
   * Settles the value for good, so a later engine choice can never turn the microphone on. Idempotent; run at every
   * start. Nothing is settled while the engine choice can't be read: the next start tries again. A lost switch stays
   * lost (off, and said so) until someone here sets it, except on the Portal that was listening on livekit.
   */
  @Synchronized
  fun migrate(context: Context) {
    val stored = stored(context)
    when {
      stored != null -> WakeHereCopy.of(context).save(stored)
      lost(context) -> if (survives(context)) set(context, true)
      WakeEngineChoice.known(context) -> set(context, initial(WakeEngineChoice.choice(context)))
    }
  }

  /** On disk before it returns. The copy may say Off too early, never On too long. */
  @Synchronized
  fun set(context: Context, on: Boolean) {
    if (!on) WakeHereCopy.of(context).save(false)
    prefs(context).edit().putBoolean(KEY, on).commit()
    if (on) WakeHereCopy.of(context).save(true)
  }

  /** A value is stored (or known to be lost), so [migrate] has nothing left to decide. */
  internal fun settled(context: Context): Boolean = stored(context) != null || lost(context)

  private fun stored(context: Context): Boolean? =
      runCatching { prefs(context).let { if (it.contains(KEY)) it.getBoolean(KEY, false) else null } }.getOrNull()

  /** No value although there was one: a file without it, or the second copy remembers. */
  private fun lost(context: Context): Boolean =
      WakeHereCopy.prefsFile(context, PREFS) != null || WakeHereCopy.of(context).load() != WakeHereCopy.Saved.None

  private fun survives(context: Context): Boolean =
      WakeEngineChoice.livekit(context) && WakeHereCopy.of(context).load() == WakeHereCopy.Saved.Known(true)

  /** Whether any wake code may use the microphone or open Jarvis: the person's switch, then the operator's. */
  fun allowed(context: Context): Boolean = isOn(context) && !WakeEngineChoice.off(context)

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
