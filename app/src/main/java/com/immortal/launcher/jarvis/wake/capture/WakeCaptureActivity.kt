/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.immortal.launcher.ControlCenterConfig
import com.immortal.launcher.GuestMode
import com.immortal.launcher.R
import com.immortal.launcher.WhosThere
import com.immortal.launcher.WhosThereRole
import com.immortal.launcher.WhosThereView
import com.immortal.launcher.memory.MemoryAccess
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import com.immortal.launcher.ui.theme.PortalPrimeTheme

/**
 * Settings › Jarvis › *Teach Jarvis your voice*. The owner records their own real "Jarvis" / "Hey Jarvis" takes so a
 * personal wake model can be trained on the in-room voice the synthetic model misses (docs/plans/jarvis-wake-training
 * §3.2). Owner-only: only the recognised adult in front may open it ([WakeCaptureAccess]). Consent is asked every
 * session, never remembered. Clips stay on this Portal in app-private storage ([WakeCaptureStore]) and are copied off
 * over USB; nothing is uploaded and nothing is logged beyond counts.
 */
class WakeCaptureActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    setTheme(R.style.Theme_SampleApp)
    super.onCreate(savedInstanceState)
    setContent { PortalPrimeTheme(darkTheme = false) { WakeCaptureRoot(onClose = ::finish) } }
  }

  companion object {
    fun open(context: Context) {
      runCatching {
        context.startActivity(Intent(context, WakeCaptureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
      }
    }
  }
}

@Composable
private fun WakeCaptureRoot(onClose: () -> Unit) {
  BackHandler(onBack = onClose)
  val context = LocalContext.current.applicationContext
  val palette = LocalApprovedPalette.current
  val who by WhosThere.state.collectAsState()
  val access = remember(who) { ownerAccessNow(context) }
  Box(Modifier.fillMaxSize().background(palette.background)) {
    when (access) {
      is WakeCaptureAccess.Verdict.Locked -> WakeCaptureLocked(access.reason, onClose)
      WakeCaptureAccess.Verdict.Owner -> OwnerSession(context, onClose)
    }
  }
}

@Composable
private fun OwnerSession(context: Context, onClose: () -> Unit) {
  val store = remember { WakeCaptureStore.open(context) }
  if (store == null) {
    WakeCaptureUnavailable(onClose)
    return
  }
  val controller = remember(store) { WakeCaptureController(store, WakeCaptureFacts.of(context)) }
  DisposableEffect(controller) { onDispose { controller.cancel() } }
  val ui by controller.ui.collectAsState()
  WakeCaptureScreen(ui, WakeCaptureStore.path(context), controller, onClose)
}

/** The owner gate, read from Who's There + guest/kids mode (mirrors [com.immortal.launcher.memory.JarvisMemory]).
 * A dedicated owner-recording build (-PportalWakeCaptureOpen=true) opens it without face recognition, for Portals
 * where face enrolment isn't set up; production keeps the gate. */
private fun ownerAccessNow(context: Context): WakeCaptureAccess.Verdict {
  if (com.immortal.launcher.BuildConfig.WAKE_CAPTURE_OPEN) return WakeCaptureAccess.Verdict.Owner
  val ui = WhosThere.state.value
  fun role(id: String): MemoryAccess.Role = when (ui.person(id)?.role) {
    WhosThereRole.ADULT -> MemoryAccess.Role.ADULT
    WhosThereRole.TEEN -> MemoryAccess.Role.TEEN
    WhosThereRole.KID, null -> MemoryAccess.Role.KID // unknown id: the most protected
  }
  val who = when (val view = ui.view) {
    WhosThereView.Shared -> WakeCaptureAccess.Who.Nobody
    is WhosThereView.Personal -> if (view.othersNear) WakeCaptureAccess.Who.Several
        else WakeCaptureAccess.Who.One(role(view.personId))
    is WhosThereView.Family -> WakeCaptureAccess.Who.Several
  }
  val kids = runCatching { ControlCenterConfig.load(context).kids }.getOrDefault(true)
  return WakeCaptureAccess.decide(WakeCaptureAccess.Inputs(GuestMode.isOn(), kids, who))
}
