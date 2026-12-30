/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * How the lamp was last set on this Portal: brightness, warmth and red light. Never whether it was on, so
 * nothing here can turn it on. Like [ConverterStore] this is where the screen was left, not a user setting,
 * so it has no registry spec. StartupPrefsWarmup loads the file, so reading it before a first frame doesn't wait.
 */
internal object LampStore {
  const val PREFS = "immortal_lamp"
  private const val KEY_BRIGHTNESS = "brightness"
  private const val KEY_WARMTH = "warmth"
  private const val KEY_RED = "red"
  private val DEFAULT = ApprovedLampState()

  /** A missing, wrong-typed or out-of-range value gives that value's default. */
  fun load(context: Context): ApprovedLampState {
    val saved = prefs(context).all
    return ApprovedLampState(
        brightness = level(saved[KEY_BRIGHTNESS], ApprovedLampControl.BRIGHTNESS, DEFAULT.brightness),
        warmth = level(saved[KEY_WARMTH], ApprovedLampControl.WARMTH, DEFAULT.warmth),
        red = saved[KEY_RED] as? Boolean ?: DEFAULT.red,
    )
  }

  /** Call when a change ends, not on every slider step. The disk write happens in the background. */
  fun save(context: Context, state: ApprovedLampState) {
    if (state == load(context)) return
    prefs(context).edit()
        .putFloat(KEY_BRIGHTNESS, state.brightness)
        .putFloat(KEY_WARMTH, state.warmth)
        .putBoolean(KEY_RED, state.red)
        .apply()
  }

  private fun level(saved: Any?, control: ApprovedLampControl, default: Float): Float {
    val value = saved as? Float ?: return default
    return if (value >= control.min / 100f && value <= 1f) value else default // false for NaN too
  }

  private fun prefs(context: Context): SharedPreferences =
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** The controls' state, as last left; read again on resume, because the lamp display and the other controls save too. */
@Composable
internal fun rememberKeptLampState(): MutableState<ApprovedLampState> {
  val context = LocalContext.current.applicationContext
  val state = remember { mutableStateOf(LampStore.load(context)) }
  val resume = rememberApprovedResume()
  LaunchedEffect(resume) { state.value = LampStore.load(context) }
  return state
}
