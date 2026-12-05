/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.core.content.ContextCompat

private const val TAG = "ImmortalCcOverlay"

/**
 * How an in-Home composable opens Control Center. Provided by [LauncherScreen] as the in-window overlay-open
 * when [BuildConfig.PORTAL_INWINDOW_SURFACES] is on; null otherwise (flag off, or composed outside Home, e.g.
 * the standalone app switcher), in which case readers fall back to `ControlCenterActivity.open(context)`.
 */
internal val LocalOpenControlCenter = compositionLocalOf<(() -> Unit)?> { null }

/**
 * Control Center hosted as an in-window LAYER (flag [BuildConfig.PORTAL_INWINDOW_SURFACES]) instead of the
 * separate opaque [ControlCenterActivity]. It composes the exact same screen ([CcApp]) in Home's window over
 * a hidden-but-alive Home, so closing it ([onClose], wired to [CcApp]'s own Back/root-exit) returns to Home
 * as an alpha flip with no surface teardown.
 *
 * [ControlCenterActivity]'s Activity bookkeeping is reproduced as effects scoped to this layer's composition:
 *  - [ControlCenter.setVisible]/[ControlCenter.reloadSettings] on appear (visible-first, so the reload's
 *    publish builds its models on the engine thread, as [ControlCenterActivity.onStart] does) and
 *    `setVisible(false)` on disappear.
 *  - [CcGpuTrim] started/stopped, so the renderer's UI_HIDDEN trim runs ~4 s after the layer goes (Home never
 *    gets UI_HIDDEN while it is in front), and a quick re-open keeps the cache.
 *  - [HomeOverlayState.controlCenterShown] for Jarvis screen context (HomeActivity's tracked entry reads it).
 *  - [ccMotionAllowed]: animations run only while this layer is up with the screen interactive and no dream on
 *    top. The SCREEN/DREAM receivers are scoped to the layer here (the Activity version is in its lifecycle).
 */
@Composable
internal fun ControlCenterOverlay(onClose: () -> Unit) {
  val context = LocalContext.current

  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(context, lifecycleOwner) {
    HomeOverlayState.controlCenterShown = true
    CcGpuTrim.instance.started()
    // Visible only while Home is started, as ControlCenterActivity's onStart/onStop: the layer outlives
    // screen-off and the photo frame, and staying "visible" kept the full live subscription running all night
    // and suppressed alert banners ("on screen") while the screensaver showed (found 2026-12-04).
    var shown = false
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_START -> if (!shown) {
          shown = true
          // Visible first, then reload: the reload's publish is a visible one, so the plan models are built on
          // the engine thread rather than the main thread (same order as ControlCenterActivity.onStart).
          ControlCenter.setVisible(context, true)
          ControlCenter.reloadSettings(context)
          // Jarvis's home control asks "is a Control Center on screen?" before opening one. The layer never
          // registered, so "unlock the front door" opened a second, sheet-less Control Center on top while the
          // confirm landed on this layer (found 2026-12-04).
          CcJarvisHome.screenStarted()
          Log.i(TAG, "Control Center layer visible")
        }
        Lifecycle.Event.ON_STOP -> if (shown) {
          shown = false
          ControlCenter.setVisible(context, false)
          CcJarvisHome.screenStopped()
          Log.i(TAG, "Control Center layer hidden (Home stopped)")
        }
        else -> Unit
      }
    }
    // addObserver replays ON_START at once when Home is already started.
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      if (shown) { ControlCenter.setVisible(context, false); CcJarvisHome.screenStopped() }
      HomeOverlayState.controlCenterShown = false
      CcGpuTrim.instance.stopped()
      Log.i(TAG, "Control Center layer removed; renderer trim scheduled")
    }
  }

  var interactive by remember { mutableStateOf(true) }
  var dreaming by remember { mutableStateOf(false) }
  DisposableEffect(context) {
    val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    interactive = power?.isInteractive != false
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(c: Context, intent: Intent) {
        when (intent.action) {
          Intent.ACTION_DREAMING_STARTED -> dreaming = true
          Intent.ACTION_DREAMING_STOPPED -> dreaming = false
        }
        interactive = power?.isInteractive != false
      }
    }
    ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
      addAction(Intent.ACTION_SCREEN_ON)
      addAction(Intent.ACTION_SCREEN_OFF)
      addAction(Intent.ACTION_DREAMING_STARTED)
      addAction(Intent.ACTION_DREAMING_STOPPED)
    }, ContextCompat.RECEIVER_NOT_EXPORTED)
    onDispose { runCatching { context.unregisterReceiver(receiver) } }
  }

  val motion = ccMotionAllowed(
      resumed = true,
      interactive = interactive,
      screen = if (dreaming) ScreenState.DREAMING else ScreenState.INTERACTIVE)

  // The exact same screen the Activity shows; CcApp owns its own theme and Back handling (root Back → onExit).
  // The same 64 dp touch-target floor as ControlCenterActivity: the layer (the default path) lacked it, so
  // header pills, Undo and room buttons fell to 57–60 dp (found 2026-12-04).
  ProvideHearthpaneTouchTargets {
    CcApp(motion = motion, initialScreen = CcScreen.MAP, requested = null, onExit = onClose, firstDraw = null)
  }
}
