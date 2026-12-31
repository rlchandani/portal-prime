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

/**
 * The sunrise light for its page. [unread]: its settings can't be read, but it is armed as [config] says. [locked]: they
 * can't be read, so nothing but "off" can be saved ([SunriseConfig.wouldLose]).
 */
internal data class ShownSunrise(val config: SunriseConfig.Config, val unread: Boolean, val locked: Boolean = false) {
  /** The note under the card. */
  fun note(state: SettingsSaveState): String = when {
    state.saving -> "Saving changes…"
    state.failed && locked -> "These settings can’t be read right now, so they can’t be changed. Restart the Portal and try again."
    state.failed -> "Some changes couldn't be saved. Try again."
    unread -> "Can’t read these settings; the light may still come on. Turn it off, then set it again."
    !config.enabled -> "Turn on Sunrise alarm to set your wake time, days and light ramp."
    else -> "Choose your wake time and gradual light ramp."
  }

  companion object {
    /** Never throws, so opening the page is never taken for a failed save. Never arm or save from it. */
    fun of(context: Context): ShownSunrise {
      val saved = SunriseConfig.loadForScreen(context)
      val armed = if (!SunriseConfig.unreadable(context)) null
          else runCatching { AlarmLedgerStore.load(context).armed[WakeLightState.LEDGER_ID] }
              .onFailure { Log.w("ImmortalSunrise", "what is armed can't be read", it) }.getOrNull()
      val locked = SunriseConfig.wouldLose(context)
      if (armed == null) return ShownSunrise(saved, unread = false, locked)
      val known = AlarmLedger.config(armed)
      val at = Calendar.getInstance().apply { timeInMillis = armed.atMs }
      return ShownSunrise(saved.copy(enabled = true, hour = known?.hour ?: at.get(Calendar.HOUR_OF_DAY),
          minute = known?.minute ?: at.get(Calendar.MINUTE), days = known?.days.orEmpty()), unread = true, locked)
    }
  }
}
