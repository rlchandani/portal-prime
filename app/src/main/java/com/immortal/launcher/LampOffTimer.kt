/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The lamp's "Off in" row. Off by default and per Portal; the time itself is chosen anew each time the lamp opens. */
internal object LampOffConfig {
  // In LampStore's file: that one is read into memory before the lamp opens.
  private const val KEY_ENABLED = "off_by_itself"
  /** Emulator checks can't wait 15 minutes. Never read in a release build. */
  private const val KEY_TEST_MINUTE_MS = "off_test_minute_ms"

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(LampStore.PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()

  fun minuteMs(c: Context): Long =
      if (!BuildConfig.PORTAL_SCREENSAVER_TEST_SOURCE) LampOffTimer.MINUTE_MS
      else prefs(c).getInt(KEY_TEST_MINUTE_MS, LampOffTimer.MINUTE_MS.toInt()).toLong().coerceIn(500L, LampOffTimer.MINUTE_MS)
}

/**
 * When the lamp goes out: the full light, a last minute of fading, off. Pure. [endMs] is elapsed time, so a changed
 * clock doesn't move it. The fade is only ever worked out from the lamp's brightness ([level]), never kept as it.
 */
internal data class LampOffTimer(
    val minutes: Int = NEVER,
    val endMs: Long = 0L,
    /** The screen was put to sleep; the time starts again when the lamp is woken. */
    val over: Boolean = false,
    val minuteMs: Long = MINUTE_MS,
) {
  sealed class Phase {
    object Never : Phase()
    data class Light(val untilFadeMs: Long) : Phase()
    /** [done]: 0 with the full light, 1 at the lowest. */
    data class Fading(val done: Float) : Phase()
    object Off : Phase()
    object Over : Phase()
  }

  fun phase(now: Long): Phase {
    val left = endMs - now
    return when {
      minutes == NEVER -> Phase.Never
      over -> Phase.Over
      left > minuteMs -> Phase.Light(left - minuteMs)
      left > 0L -> Phase.Fading(1f - left.toFloat() / minuteMs)
      else -> Phase.Off
    }
  }

  fun level(brightness: Float, now: Long): Float = when (val phase = phase(now)) {
    is Phase.Never, is Phase.Light -> brightness
    is Phase.Fading -> brightness + (LOWEST - brightness) * phase.done
    is Phase.Off, is Phase.Over -> LOWEST
  }

  fun chosen(minutes: Int, now: Long): LampOffTimer =
      copy(minutes = minutes, endMs = now + minutes * minuteMs, over = false)

  /** Somebody's hand: from the fade on it gives the same time again. */
  fun touched(now: Long): LampOffTimer = when (phase(now)) {
    is Phase.Never, is Phase.Light -> this
    is Phase.Fading, is Phase.Off, is Phase.Over -> chosen(minutes, now)
  }

  /** At least [light] more minutes of the full light, and then the whole fade. */
  fun held(now: Long, light: Int = 0): LampOffTimer =
      if (minutes == NEVER || over) this else copy(endMs = maxOf(endMs, now + (light + 1) * minuteMs))

  /** The lamp is in front (again). Woken after it went out: the same time again. Uncovered: never out at once. */
  fun shown(now: Long): LampOffTimer = if (over) chosen(minutes, now) else held(now)

  /** Something came up after the lamp went out: the full light, and at least the whole fade once more. */
  fun relit(now: Long): LampOffTimer = copy(over = false).held(now)

  fun slept(): LampOffTimer = if (minutes == NEVER) this else copy(over = true)

  /** What a rebuilt screen had saved. An end further away than the whole time is from before a reboot. */
  fun restored(minutes: Int, endMs: Long, over: Boolean, now: Long): LampOffTimer = when {
    minutes == NEVER || minutes !in CHOICES -> this
    endMs - now > minutes * minuteMs -> chosen(minutes, now)
    else -> copy(minutes = minutes, endMs = endMs, over = over)
  }

  companion object {
    const val NEVER = 0
    const val MINUTE_MS = 60_000L
    /** The lamp's own lower bound. */
    const val LOWEST = .05f
    val CHOICES = listOf(NEVER, 15, 30, 60)
  }
}

/** One lamp screen's [LampOffTimer]. [step] is the only place that turns the screen off. Main thread. */
internal class LampOff(
    private val now: () -> Long,
    private val somethingFirst: () -> Boolean,
    private val sleep: () -> Boolean,
    private val leave: () -> Unit,
    /** Keep the screen on again after [sleep] had let it go. */
    private val stayLit: () -> Unit,
    minuteMs: Long = LampOffTimer.MINUTE_MS,
) {
  var timer = LampOffTimer(minuteMs = minuteMs)
    private set(value) {
      field = value
      minutes = value.minutes
    }
  /** What the row shows; the timer itself changes too often to be drawn from. */
  var minutes by mutableStateOf(LampOffTimer.NEVER)
    private set

  fun level(brightness: Float): Float = timer.level(brightness, now())

  fun choose(minutes: Int) { timer = timer.chosen(minutes, now()) }

  /** True when it changed something: the full light is back. */
  fun touched(): Boolean {
    val next = timer.touched(now())
    if (next == timer) return false
    timer = next
    return true
  }

  /** The percent sheet opened or closed. It is a window of its own, so touches in it aren't seen here. */
  fun sheetChanged() { timer = timer.held(now(), light = SHEET_MINUTES) }

  /** Another screen is about to lie over the lamp: the fade must not darken it. */
  fun covered() { timer = timer.held(now()) }

  fun shown() { timer = timer.shown(now()) }

  fun slept() { timer = timer.slept() }

  fun restore(minutes: Int, endMs: Long, over: Boolean) { timer = timer.restored(minutes, endMs, over, now()) }

  /**
   * What is due now, and in how many milliseconds to look again; null when nothing more is due. While something comes
   * first the light is full and the last minute starts afterwards. After [sleep] it keeps looking until the lamp is
   * paused: a card can light the screen before that, and then no resume follows.
   */
  fun step(): Long? {
    val phase = timer.phase(now())
    if (phase is LampOffTimer.Phase.Never) return null
    if (phase is LampOffTimer.Phase.Light) return phase.untilFadeMs
    if (somethingFirst()) {
      timer = timer.relit(now())
      if (phase is LampOffTimer.Phase.Over) stayLit()
      return STEP_MS
    }
    if (phase is LampOffTimer.Phase.Fading || phase is LampOffTimer.Phase.Over) return STEP_MS
    if (sleep()) {
      timer = timer.slept()
      return STEP_MS
    }
    // The usual timeout works again once the lamp is gone.
    timer = timer.chosen(LampOffTimer.NEVER, now())
    leave()
    return null
  }

  private companion object {
    const val STEP_MS = 500L
    const val SHEET_MINUTES = 2
  }
}

/** What the lamp never puts the screen to sleep under. */
internal object LampOffGuard {
  /** [card]: something of the household's is drawn over the lamp without taking its place. */
  fun somethingFirst(context: Context, card: () -> Boolean = { RoomLookCover.household.showing() }): Boolean =
      ScreenOwner.ownsScreen() || CallInProgress.id != null || RoutineScheduler.inCall(context) || inMetaHome() ||
          timerRings() || card()

  /** Its card needs the accessibility service; the sound doesn't. */
  private fun timerRings(): Boolean = SharedTimers.timers.value.any { it.state == SharedTimerState.RINGING }

  /** Meta's own calls don't all set the audio mode; an old handoff, or one to another app, is no call. */
  private fun inMetaHome(): Boolean = DreamPolicy.inStockHandoff && DreamPolicy.portalHomeHandoff &&
      !DreamPolicy.bridgeIsStale(DreamPolicy.bridgeAt, System.currentTimeMillis())
}
