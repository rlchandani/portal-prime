/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.util.Log
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat

private const val TAG = "ImmortalSsOverlay"

/**
 * The screensaver on-demand preview hosted as an in-window LAYER (flag [BuildConfig.PORTAL_INWINDOW_SURFACES])
 * instead of the separate opaque [PhotoFramePreviewActivity]. It hosts the SAME [PhotoFrameController] view in
 * Home's window over a hidden-but-alive Home, so tap/Back returns to Home as an alpha flip with no surface
 * teardown. [PhotoFrameController] is host-agnostic ("hosts forward their touch events here", [setHostActive]),
 * so this reuses it unchanged; the one difference is the telemetry host label falls to UNKNOWN (not PREVIEW),
 * which is attribution only.
 *
 * Scope: the plain DAYTIME preview only (the Screensaver tile when not in the overnight window). Overnight
 * sleep and the night clock keep the Activity path (their window-sleep / dimming semantics), and so does the
 * real system Dream ([PhotoDreamService]) and its force-wake dream→activity handover ([ImmortalDreamNavigation],
 * which this overlay deliberately does NOT touch).
 *
 * [PhotoFramePreviewActivity]'s host work is reproduced as effects scoped to this layer's composition:
 *  - keep-screen-on ([DreamPolicy.holdScreenOn]) + the POWER_CONNECTED/DISCONNECTED receiver that re-applies it,
 *    on Home's window (cleared on dispose).
 *  - [NightWindowBrightness] wired to [PhotoFrameController.onNightClockChanged] (restored on dispose).
 *  - the SCREEN_ON/OFF receiver → host-active ([setHostActive]) + brightness-active.
 *  - [SleepScheduler.onScreensaverStarted] on show and [SleepScheduler.onReturnedToLauncher] on dismiss (what
 *    HomeActivity.onResume does when returning from the frame Activity).
 *  - [CcGpuTrim] started/stopped (shared renderer trim ~4 s after it hides).
 *  - tap-to-exit / viewer controls forwarded to the controller; Back exits too. (The Jarvis orb is a separate
 *    content view on top of Home, so it keeps working without the Activity's window-level hit-test routing.)
 *  - [ScreensaverOverlayState] so Home's [IdleFrameTimer] won't launch a competing frame Activity while it is up.
 */
@Composable
internal fun ScreensaverOverlay(onClose: () -> Unit) {
  val context = LocalContext.current
  val activity = context as Activity
  val window = activity.window

  val frame = remember { PhotoFrameController(activity, showWelcome = false, interactivePreview = true) }
  // Build the view now (at composition), so it exists before start() in the DisposableEffect and the
  // AndroidView factory reuses the same instance.
  val frameView = remember { frame.view }
  val nightBrightness = remember { NightWindowBrightness(activity, window) }
  val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle

  // The same exit as a tap: closing alone left presence on "dreaming" over Home.
  BackHandler { frame.onExit?.invoke() ?: onClose() }

  DisposableEffect(Unit) {
    ScreensaverOverlayState.shown = true
    CcGpuTrim.instance.started()
    frame.interactivePreview = true
    frame.onExit = { PresenceHub.onInteraction(activity); onClose() }
    frame.onNightClockChanged = { night ->
      nightBrightness.setNight(night, ScreensaverConfig.load(activity).nightClockBrightness)
    }

    fun applyKeepScreenOn() {
      val cfg = ScreensaverConfig.load(activity)
      val keep = DreamPolicy.holdScreenOn(
          mode = cfg.presenceMode,
          hasBattery = DreamPolicy.hasBattery(activity),
          batterySaver = cfg.batterySaver,
          powered = DreamPolicy.isPowered(activity))
      if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    fun updateHostVisibility() {
      val power = activity.getSystemService(Context.POWER_SERVICE) as PowerManager
      // Home stopped (the frame Activity on top) pauses this frame too; it kept decoding and playing underneath, a
      // second slideshow behind the first (found 2026-12-05). A dream doesn't stop Home: [DreamFrameCover] says so.
      val visible = DreamFrameCover.hostActive(
          started = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED),
          interactive = power.isInteractive, photoShown = frame.photoShown)
      nightBrightness.setActive(visible)
      frame.setHostActive(visible)
    }

    applyKeepScreenOn()
    frame.start()
    updateHostVisibility()
    val lifecycleObserver = androidx.lifecycle.LifecycleEventObserver { _, event ->
      if (event == androidx.lifecycle.Lifecycle.Event.ON_START || event == androidx.lifecycle.Lifecycle.Event.ON_STOP) updateHostVisibility()
    }
    lifecycle.addObserver(lifecycleObserver)
    val onDreamCover: () -> Unit = { updateHostVisibility() }
    DreamFrameCover.observe(onDreamCover)
    frame.onFirstPhoto = onDreamCover

    val screenReceiver = object : BroadcastReceiver() {
      override fun onReceive(c: Context, i: Intent) { updateHostVisibility() }
    }
    ContextCompat.registerReceiver(activity, screenReceiver,
        IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) },
        ContextCompat.RECEIVER_NOT_EXPORTED)

    // Start (or keep) the idle screen-off countdown for this screensaver session.
    SleepScheduler.onScreensaverStarted(activity)

    val powerReceiver = if (DreamPolicy.hasBattery(activity)) object : BroadcastReceiver() {
      override fun onReceive(c: Context, i: Intent) { applyKeepScreenOn() }
    } else null
    powerReceiver?.let {
      activity.registerReceiver(it, IntentFilter().apply {
        addAction(Intent.ACTION_POWER_CONNECTED)
        addAction(Intent.ACTION_POWER_DISCONNECTED)
      })
    }

    Log.i(TAG, "screensaver preview shown as in-window layer")
    onDispose {
      lifecycle.removeObserver(lifecycleObserver)
      DreamFrameCover.stopObserving(onDreamCover)
      runCatching { activity.unregisterReceiver(screenReceiver) }
      powerReceiver?.let { runCatching { activity.unregisterReceiver(it) } }
      window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      nightBrightness.close()
      frame.stop()
      // Back on the launcher: end the idle session, as HomeActivity.onResume does after the frame Activity.
      SleepScheduler.onReturnedToLauncher(activity)
      ScreensaverOverlayState.shown = false
      CcGpuTrim.instance.stopped()
      Log.i(TAG, "screensaver preview layer removed")
    }
  }

  // Forward touches to the controller exactly as PhotoFramePreviewActivity.dispatchTouchEvent does (tap = exit,
  // horizontal swipe = prev/next, viewer controls for native photo zoom). The orb sits in its own content view
  // above Home, so it receives its own touches before this layer and needs no explicit routing here.
  AndroidView(
      factory = { ctx ->
        object : FrameLayout(ctx) {
          override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (frame.dispatchViewerControls(ev)) return true
            frame.onTouch(ev)
            return true
          }
        }.apply {
          layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
          addView(frameView)
        }
      },
      modifier = Modifier.fillMaxSize())
}
