/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.util.Calendar

/** The main alarm for the screens. [unread]: its settings can't be read, but it is armed, so [config] is what will ring. */
internal data class ShownAlarm(val config: AlarmConfig.Config, val unread: Boolean) {
  companion object {
    /** Where there is no room for [UNREAD]. */
    const val UNREAD_SHORT = "Can’t read this alarm; it may still ring"
    const val UNREAD = "Can’t read this alarm; it may still ring. Turn it off, then set it again."
    const val NOT_SAVED = "Couldn’t save the alarm. Try again."
    /** Trying again can't work before a restart. */
    const val CANT_CHANGE = "This alarm can’t be read right now, so it can’t be changed. Restart the Portal and try again."
    const val SILENCED = "This alarm won’t ring now, but that couldn’t be saved. It may be back after a restart."

    /** What to say when saving the main alarm failed with [e]. */
    fun saveError(e: Exception): String = when (e) {
      is AlarmSilencedException -> SILENCED
      is AlarmsUnreadableException -> CANT_CHANGE
      else -> NOT_SAVED
    }

    /** Never closes the screen. Never arm or save from it. */
    fun of(context: Context): ShownAlarm {
      val armed = if (!AlarmConfig.unreadable(context)) null
          else runCatching { AlarmLedgerStore.load(context).armed[MoreAlarms.MAIN_ID] }
              .onFailure { Log.w("ImmortalAlarm", "what is armed can't be read", it) }.getOrNull()
      if (armed == null) return ShownAlarm(AlarmConfig.loadForScreen(context), unread = false)
      return ShownAlarm(asArmed(armed), unread = true)
    }

    /** Every alarm, the main one as [of] shows it. Settings that can't be opened throw, as in [MoreAlarms.all]. */
    fun all(context: Context): List<MoreAlarms.Alarm> =
        MoreAlarms.all(context).map { if (it.id == MoreAlarms.MAIN_ID) it.copy(config = of(context).config) else it }

    /** The alarms that are armed though their settings can't be read, as they were armed. */
    fun unread(context: Context): List<MoreAlarms.Alarm> = AlarmLedgerStore.load(context).armed.values
        .filter { it.id in MoreAlarms.MAIN_ID..MoreAlarms.MAX && AlarmScheduler.unreadable(context, it.id) }
        .sortedBy { it.id }.map { MoreAlarms.Alarm(it.id, asArmed(it)) }

    private fun asArmed(armed: AlarmLedger.Armed): AlarmConfig.Config {
      AlarmLedger.config(armed)?.let { return it }
      val at = Calendar.getInstance().apply { timeInMillis = armed.atMs }
      return AlarmConfig.Config(true, at.get(Calendar.HOUR_OF_DAY), at.get(Calendar.MINUTE), armed.label, emptySet())
    }
  }
}

/** Turned off, but neither its settings nor the ledger could be saved: what was armed is gone until a restart. */
internal class AlarmSilencedException(cause: Exception) : Exception("alarm silenced, not saved", cause)
