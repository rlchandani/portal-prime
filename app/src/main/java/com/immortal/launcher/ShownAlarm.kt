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

/** The main alarm for its page. [unread]: its settings can't be read, but it is armed, so [config] is what will ring. */
internal data class ShownAlarm(val config: AlarmConfig.Config, val unread: Boolean) {
  companion object {
    const val UNREAD = "Can’t read this alarm; it may still ring. Turn it off, then set it again."
    const val SILENCED = "This alarm won’t ring now, but that couldn’t be saved. It may be back after a restart."

    /** Never closes the screen. Never arm or save from it. */
    fun of(context: Context): ShownAlarm {
      val armed = if (!AlarmConfig.unreadable(context)) null
          else runCatching { AlarmLedgerStore.load(context).armed[MoreAlarms.MAIN_ID] }
              .onFailure { Log.w("ImmortalAlarm", "what is armed can't be read", it) }.getOrNull()
      if (armed == null) return ShownAlarm(AlarmConfig.loadForScreen(context), unread = false)
      return ShownAlarm(AlarmLedger.config(armed) ?: onceAt(armed), unread = true)
    }

    private fun onceAt(armed: AlarmLedger.Armed): AlarmConfig.Config {
      val at = Calendar.getInstance().apply { timeInMillis = armed.atMs }
      return AlarmConfig.Config(true, at.get(Calendar.HOUR_OF_DAY), at.get(Calendar.MINUTE), armed.label, emptySet())
    }
  }
}

/** Turned off, but its settings could neither be read nor saved: what was armed is gone until they can be read again. */
internal class AlarmSilencedException(cause: Exception) : Exception("alarm silenced, not saved", cause)
