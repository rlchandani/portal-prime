/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log

/** Tools and Settings share field-scoped writes, scheduling and current-value readback. */
internal object ToolsAlarmEdits {
  const val SNOOZE_ENDED = "Snooze ended"

  fun setEnabled(context: Context, on: Boolean,
      reschedule: () -> Unit = { AlarmScheduler.reschedule(context) }): AlarmConfig.Config =
      alarmSettingsEditor(context, reschedule).setEnabled(on)

  /** The switch on Home and in Tools: the alarm as it is afterwards, and what to tell the household, if anything. */
  fun turn(context: Context, on: Boolean): Pair<ShownAlarm, String?> = try {
    ShownAlarm(setEnabled(context, on), unread = false) to null
  } catch (_: AlarmSilencedException) {
    ShownAlarm.of(context) to ShownAlarm.SILENCED
  }

  /**
   * The switch on Home: turns the very alarm it stands beside on or off, as [wanted] says, and re-arms it. What to tell
   * the household when that didn't work or ended a snooze, which turning it on again doesn't bring back; else null.
   * Another alarm that is no longer the one Home showed is left alone.
   */
  fun turnShown(context: Context, wanted: MoreAlarms.Alarm): String? = try {
    val on = wanted.config.enabled
    val snoozed = wanted.id in AlarmLedgerStore.load(context).snoozes
    val note = if (wanted.id == MoreAlarms.MAIN_ID) turn(context, on).second else turnOther(context, wanted)
    // Saved as on, but not handed to Android: never let the switch promise a ring.
    note ?: when {
      !on -> SNOOZE_ENDED.takeIf { snoozed }
      AlarmLedgerStore.load(context).armed[wanted.id] == null -> AlarmSkipRequests.CHECK
      else -> AlarmWords.refused(AlarmRefusals.all.value[wanted.id])
    }
  } catch (e: Exception) {
    Log.w("ImmortalAlarm", "alarm ${wanted.id} not turned on or off", e)
    ShownAlarm.saveError(e)
  }

  private fun turnOther(context: Context, wanted: MoreAlarms.Alarm): String? {
    var refused: String? = null
    AlarmScheduler.resaving(context, wanted.id,
        reschedule = { if (refused == null) AlarmScheduler.rescheduleMore(context) }) { forgetSkip ->
      MoreAlarms.edit(context) { all ->
        val saved = all.firstOrNull { it.id == wanted.id }
        refused = when {
          saved == null -> changeError(MoreAlarms.Change.Gone)
          saved.config.copy(enabled = wanted.config.enabled) != wanted.config -> changeError(MoreAlarms.Change.Different)
          else -> null
        }
        if (refused == null) {
          forgetSkip()
          MoreAlarms.put(all, wanted)
        } else all
      }
      if (refused == null && !wanted.config.enabled) AlarmScheduler.cancelSnooze(context, wanted.id)
    }
    return refused
  }

  fun setTime(context: Context, hour: Int, minute: Int,
      reschedule: () -> Unit = { AlarmScheduler.reschedule(context) }): AlarmConfig.Config =
      alarmSettingsEditor(context, reschedule).setTime(hour, minute)

  fun toggleDay(context: Context, day: Int,
      reschedule: () -> Unit = { AlarmScheduler.reschedule(context) }): AlarmConfig.Config =
      alarmSettingsEditor(context, reschedule).toggleDay(day)
}
