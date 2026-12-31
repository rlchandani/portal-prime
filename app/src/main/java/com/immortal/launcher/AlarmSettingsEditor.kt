/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

internal interface AlarmSettingsEditorBackend {
  fun read(): AlarmConfig.Config
  /** [read] to show it only: settings that can't be read must not close the screen. Never save from it. */
  fun show(): ShownAlarm = ShownAlarm(read(), unread = false)
  fun setEnabled(value: Boolean)
  fun setHour(value: Int)
  fun setMinute(value: Int)
  fun setTime(hour: Int, minute: Int)
  fun setDays(value: Set<Int>)
  fun reschedule()
  /** Runs [change], which writes, then re-arms. */
  fun saving(change: () -> Unit) { change(); reschedule() }
  /** The household saved the time the alarm already has: nothing to write, but it expects a ring. */
  fun savedUnchanged() {}
  /**
   * Turning it off couldn't be saved. When it can't be read either, it is now no longer armed: true when it also stays
   * off, false when a restart may bring it back. Null when it can be read.
   */
  fun silenceUnreadable(): Boolean? = null
  /** The alarm was turned off: its pending snooze goes too. Any other edit keeps the snooze. */
  fun cancelSnooze() {}
}

/** Immediate field edits never replay a stale enabled flag, label or repeat selection. */
internal class AlarmSettingsEditor(private val backend: AlarmSettingsEditorBackend) {
  private var shown: ShownAlarm = backend.show()
  val snapshot: AlarmConfig.Config get() = shown.config
  /** [snapshot] is what will ring, not what is saved: that can't be read. */
  val unread: Boolean get() = shown.unread

  fun refresh(): AlarmConfig.Config = backend.show().also { shown = it }.config

  /**
   * Off is off: an alarm that can't be read or saved is silenced all the same, with an [AlarmSilencedException] when it
   * may be back after a restart.
   */
  fun setEnabled(value: Boolean): AlarmConfig.Config = try {
    edit {
      backend.setEnabled(value)
      if (!value) backend.cancelSnooze()
    }
  } catch (e: Exception) {
    val staysOff = (if (value) null else backend.silenceUnreadable()) ?: throw e
    val now = refresh()
    if (!staysOff) throw AlarmSilencedException(e)
    now
  }
  fun stepHour(delta: Int) = edit {
    backend.setHour((backend.read().hour + delta + 24) % 24)
  }
  fun stepMinute(delta: Int) = edit {
    backend.setMinute((backend.read().minute + delta + 60) % 60)
  }
  fun setTime(hour: Int, minute: Int): AlarmConfig.Config {
    require(hour in 0..23) { "Hour must be between 0 and 23" }
    require(minute in 0..59) { "Minute must be between 0 and 59" }
    val latest = backend.read()
    if (latest.hour == hour && latest.minute == minute) {
      shown = ShownAlarm(latest, unread = false)
      backend.savedUnchanged()
      return latest
    }
    return edit { backend.setTime(hour, minute) }
  }
  fun toggleDay(day: Int) = edit {
    val days = backend.read().days
    backend.setDays(if (day in days) days - day else days + day)
  }

  private fun edit(change: () -> Unit): AlarmConfig.Config {
    backend.saving(change)
    return backend.read().also { shown = ShownAlarm(it, unread = false) }
  }
}

internal fun alarmSettingsEditor(
    context: Context, onReschedule: () -> Unit = { AlarmScheduler.reschedule(context) },
) =
    AlarmSettingsEditor(object : AlarmSettingsEditorBackend {
      override fun read() = runCatching { AlarmConfig.load(context) }.getOrElse { throw AlarmsUnreadableException(it) }
      override fun show() = ShownAlarm.of(context)
      override fun silenceUnreadable() = AlarmScheduler.silenceUnreadable(context)
      override fun setEnabled(value: Boolean) = AlarmConfig.setEnabled(context, value)
      override fun setHour(value: Int) = AlarmConfig.setHour(context, value)
      override fun setMinute(value: Int) = AlarmConfig.setMinute(context, value)
      override fun setTime(hour: Int, minute: Int) = AlarmConfig.setTime(context, hour, minute)
      override fun setDays(value: Set<Int>) = AlarmConfig.setDays(context, value)
      override fun reschedule() = onReschedule()
      override fun saving(change: () -> Unit) =
          AlarmScheduler.resaving(context, MoreAlarms.MAIN_ID, reschedule = { reschedule() }) { forgetSkip -> forgetSkip(); change() }
      override fun savedUnchanged() =
          AlarmScheduler.resaving(context, MoreAlarms.MAIN_ID, reschedule = null) { forgetSkip -> forgetSkip() }
      override fun cancelSnooze() = AlarmScheduler.cancelSnooze(context, MoreAlarms.MAIN_ID)
    })
