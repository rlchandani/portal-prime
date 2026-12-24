/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import com.immortal.launcher.jarvis.wake.WakeEngineChoice
import com.immortal.launcher.jarvis.wake.WakeHere
import com.immortal.launcher.jarvis.wake.WakeStatusText
import com.immortal.launcher.ui.components.OnResumeAfterFirstComposition

/** A line saying what a switch is really doing right now, shown under its title; null for every ordinary row. */
@Composable
internal fun liveSettingStatus(domainId: String, key: String): String? = when ("$domainId.$key") {
  "jarvis.wakeOnScreens" -> wakeStatus()
  "screensaver.gestureWave" -> waveStatus()
  else -> null
}

@Composable
private fun wakeStatus(): String? {
  val context = LocalContext.current
  val decision by HearthpaneWake.decision.collectAsState()
  val listening by HearthpaneWake.listening.collectAsState()
  val state = WakeHere.state(context)
  return WakeStatusText.line(state == WakeHere.State.ON, decision, listening, WakeEngineChoice.recording(context), state.problem)
}

/** [GestureCamera] can't start without camera access; looked at again when the household comes back from Android's page. */
@Composable
private fun waveStatus(): String? {
  val context = LocalContext.current
  var allowed by remember(context) { mutableStateOf(cameraAllowed(context)) }
  OnResumeAfterFirstComposition { allowed = cameraAllowed(context) }
  return waveCameraLine(allowed)
}

private fun cameraAllowed(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** Null when waving can work. Pure. */
internal fun waveCameraLine(cameraAllowed: Boolean): String? = if (cameraAllowed) null else
    "Waving needs the camera, and Hearthpane has no camera access on this Portal. Allow it in Portal & Android › App permissions."
