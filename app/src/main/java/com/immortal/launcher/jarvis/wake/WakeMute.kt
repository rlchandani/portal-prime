/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Mute "Hey Jarvis" on this Portal only (owner request 2026-12-04, after false wakes in the living room):
 * for an hour, until the morning, or until turned back on. Portal-local prefs, never synced; a timed mute
 * ends by itself ([HearthpaneWake] re-decides every minute, and [WakePolicy] reads [isMuted]). Tap-to-talk
 * still opens Jarvis while muted — only the wake word stops listening.
 */
internal object WakeMute {
  enum class Choice(val label: String) { HOUR("For 1 hour"), MORNING("Until morning"), UNTIL_ON("Until I turn it back on") }

  private const val PREFS = "hearthpane_wake_mute"
  private const val KEY = "muted_until"
  private const val MORNING_HOUR = 7
  private const val HOUR_MS = 3_600_000L

  private val mutableUntil = MutableStateFlow(0L)
  /** Epoch ms the mute ends; 0 = not muted; [Long.MAX_VALUE] = until turned back on. */
  val mutedUntil: StateFlow<Long> = mutableUntil.asStateFlow()
  @Volatile private var loaded = false

  fun until(choice: Choice, nowMs: Long, zone: TimeZone = TimeZone.getDefault()): Long = when (choice) {
    Choice.HOUR -> nowMs + HOUR_MS
    Choice.UNTIL_ON -> Long.MAX_VALUE
    Choice.MORNING -> Calendar.getInstance(zone).apply {
      timeInMillis = nowMs
      set(Calendar.HOUR_OF_DAY, MORNING_HOUR); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
      if (timeInMillis <= nowMs) add(Calendar.DAY_OF_YEAR, 1)
    }.timeInMillis
  }

  fun isMuted(untilMs: Long, nowMs: Long): Boolean = untilMs > nowMs

  fun label(untilMs: Long, nowMs: Long, zone: TimeZone = TimeZone.getDefault(), use24: Boolean): String {
    if (!isMuted(untilMs, nowMs)) return "Listening for Hey Jarvis"
    if (untilMs == Long.MAX_VALUE) return "Muted until you turn it on"
    val fmt = SimpleDateFormat(if (use24) "HH:mm" else "h:mm a", Locale.US).apply { timeZone = zone }
    val day = Calendar.getInstance(zone).apply { timeInMillis = nowMs }.get(Calendar.DAY_OF_YEAR)
    val endDay = Calendar.getInstance(zone).apply { timeInMillis = untilMs }.get(Calendar.DAY_OF_YEAR)
    return "Muted until ${fmt.format(Date(untilMs))}" + if (endDay != day) " tomorrow" else ""
  }

  /** The saved mute; first read loads it (Portal-local prefs, one Long). */
  fun current(context: Context): Long {
    if (!loaded) {
      mutableUntil.value = prefs(context).getLong(KEY, 0L)
      loaded = true
    }
    return mutableUntil.value
  }

  fun isMuted(context: Context, nowMs: Long): Boolean = isMuted(current(context), nowMs)

  fun mute(context: Context, choice: Choice, nowMs: Long = System.currentTimeMillis()) = save(context, until(choice, nowMs))

  fun unmute(context: Context) = save(context, 0L)

  private fun save(context: Context, untilMs: Long) {
    prefs(context).edit().putLong(KEY, untilMs).apply()
    mutableUntil.value = untilMs
    loaded = true
    HearthpaneWake.refresh(context)
  }

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
