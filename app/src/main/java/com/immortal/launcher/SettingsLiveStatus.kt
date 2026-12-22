/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import com.immortal.launcher.jarvis.wake.WakeEngineChoice
import com.immortal.launcher.jarvis.wake.WakeHere
import com.immortal.launcher.jarvis.wake.WakeStatusText

/** A line saying what a switch is really doing right now, shown under its title; null for every ordinary row. */
@Composable
internal fun liveSettingStatus(domainId: String, key: String): String? {
  if (domainId != "jarvis" || key != "wakeOnScreens") return null
  val context = LocalContext.current
  val decision by HearthpaneWake.decision.collectAsState()
  val listening by HearthpaneWake.listening.collectAsState()
  val state = WakeHere.state(context)
  return WakeStatusText.line(state == WakeHere.State.ON, decision, listening, WakeEngineChoice.recording(context), state.problem)
}
