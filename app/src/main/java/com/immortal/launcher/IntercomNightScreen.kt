/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

private const val CHECK_MS = 30_000L
/** Dim enough for a nursery, still readable up close to stop it. */
private const val NIGHT_LEVEL = 0.02f

/** The intercom at night (pure). */
internal object IntercomNight {
  /** Said when another screen, an alarm for one, took the page away and the sound with it. */
  const val LISTENING_STOPPED = "Listening stopped when another screen opened. Tap Listen to start again."
  const val BROADCAST_STOPPED = "The broadcast stopped when another screen opened. Start it again when you're ready."

  /** What the page says when it is taken off the screen while [mode] was running; null when nothing was. */
  fun interrupted(mode: IntercomMode): String? = when (mode) {
    IntercomMode.IDLE -> null
    IntercomMode.LISTENING, IntercomMode.CONNECTING -> LISTENING_STOPPED
    IntercomMode.BROADCAST, IntercomMode.STARTING_BROADCAST -> BROADCAST_STOPPED
  }
}

/**
 * While the intercom runs its page must stay up: leaving it, or the screen going off, ends the sound. So the screen
 * stays on, and inside the overnight window it is dimmed instead of dark ([SleepScheduler]).
 */
@Composable
internal fun IntercomNightScreen() {
  KeepInteractiveScreenAwake()
  val context = LocalContext.current
  val window = (context as? Activity)?.window ?: return
  var night by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) { while (true) { night = SleepScheduler.isOvernightNow(context); delay(CHECK_MS) } }
  // A critical alert's own window is full brightness, so it is never dimmed by this one.
  DisposableEffect(window, night) {
    val before = window.attributes.screenBrightness
    if (night) window.attributes = window.attributes.apply { screenBrightness = NIGHT_LEVEL }
    onDispose { if (night) window.attributes = window.attributes.apply { screenBrightness = before } }
  }
}
