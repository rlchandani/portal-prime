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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner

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

/**
 * The light on one screen, as last left. Another lamp screen can be open under it, so each one saves only a
 * change made here, before the next screen reads it (pause), and reads the store again when it is back (resume).
 */
internal class LampKeep(
    private val load: () -> ApprovedLampState,
    private val save: (ApprovedLampState) -> Unit,
) : LifecycleEventObserver {
  constructor(context: Context) : this({ LampStore.load(context) }, { LampStore.save(context, it) })

  var state by mutableStateOf(load())
    private set
  private var unsaved = false

  /** Every step of a slide, or a whole change; [finishChange] saves it. */
  fun change(next: ApprovedLampState) {
    if (next == state) return
    state = next
    unsaved = true
  }

  /** Does nothing without a change made here, so an old light never overwrites a newer one. */
  fun finishChange() {
    if (!unsaved) return
    unsaved = false
    save(state)
  }

  override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
    if (event == Lifecycle.Event.ON_PAUSE) finishChange()
    if (event == Lifecycle.Event.ON_RESUME && !unsaved) state = load()
  }
}

@Composable
internal fun rememberLampKeep(): LampKeep {
  val context = LocalContext.current.applicationContext
  val owner = LocalLifecycleOwner.current
  val lamp = remember { LampKeep(context) }
  DisposableEffect(owner, lamp) {
    owner.lifecycle.addObserver(lamp)
    onDispose {
      owner.lifecycle.removeObserver(lamp)
      lamp.finishChange()
    }
  }
  return lamp
}

/** A slider that is hidden or left in the middle of a slide never reports its end; leaving ends the change. */
@Composable
internal fun FinishLampChangeOnLeave(onChangeFinished: () -> Unit) {
  val finish by rememberUpdatedState(onChangeFinished)
  DisposableEffect(Unit) { onDispose { finish() } }
}
