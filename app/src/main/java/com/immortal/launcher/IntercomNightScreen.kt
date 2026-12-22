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
  DisposableEffect(window, night) {
    val before = window.attributes.screenBrightness
    if (night) window.attributes = window.attributes.apply { screenBrightness = NIGHT_LEVEL }
    onDispose { if (night) window.attributes = window.attributes.apply { screenBrightness = before } }
  }
}
