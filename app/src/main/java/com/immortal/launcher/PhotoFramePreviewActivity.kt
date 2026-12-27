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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.doOnAttach
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Full-screen photo frame as a normal activity. Three jobs:
 *  - on-demand preview (Screensaver tile),
 *  - the idle frame: Home's [IdleFrameTimer] opens it just before the system screen timeout, so Hearthpane stays
 *    in front and "Hey Jarvis" keeps listening ([IdleFramePolicy]; the dream remains the fallback), and
 *  - the continuation frame: a starting dream hands over to it at once when the frame would hold the
 *    screen ([DreamHandoverPolicy]), and when the system force-wakes the real screensaver
 *    (see [DreamPolicy]), this activity takes over seamlessly.
 *
 * Keep-screen-on policy ([DreamPolicy.holdScreenOn], keyed on [FrameMode]): in PRESENCE mode
 * the flag is never held — at each screen timeout the Portal's presence policy decides (someone
 * around → the dream, same visuals, takes over again; empty room → the device truly sleeps),
 * which is the baseline the music companion follows too. In ALWAYS_ON mode the flag is held on
 * mains / while charging / with the saver off → a permanent frame. Plug/unplug re-evaluates it.
 */
class PhotoFramePreviewActivity : ComponentActivity() {
  private lateinit var frame: PhotoFrameController
  private var powerReceiver: BroadcastReceiver? = null
  private var screenReceiver: BroadcastReceiver? = null
  private var hostStarted = false
  private val onDreamCover: () -> Unit = ::updateHostVisibility
  private var nightBrightness: NightWindowBrightness? = null

  // Read from the *latest* intent (onCreate or onNewIntent), never captured in a closure:
  // this activity is singleTask, so a relaunch while the frame is already up reuses the live
  // instance and skips onCreate entirely (issue #146 regression).
  private var launchDismissOnExit = false
  internal val isScreensaverContinuation: Boolean get() = launchDismissOnExit

  // Overnight "night clock" mode: this activity is the dimmed bedside flip clock for the window.
  private var nightClock = false
  /** The overnight mode this instance was built for; a relaunch compares against it ([OvernightRelaunch]). */
  private var overnightMode = OvernightFrame.DAY
  /** Settings this frame was built from ([ScreensaverSettingsChanges.needsRebuild] compares against them). */
  private var builtFrom: ScreensaverConfig.Settings? = null
  private var settingsReceiver: BroadcastReceiver? = null
  private val nightWatch = Handler(Looper.getMainLooper())
  // While showing the night clock, bow out the moment the window ends (within a minute), restoring
  // normal brightness and handing back to the launcher.
  private val nightWatchTick =
      object : Runnable {
        override fun run() {
          if (!SleepScheduler.isOvernightNow(this@PhotoFramePreviewActivity)) {
            finish()
            return
          }
          nightWatch.postDelayed(this, 60_000L)
        }
      }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (ScreenOwner.reclaim(this)) {
      finish()
      return
    }
    // Immersive fullscreen.
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowInsetsControllerCompat(window, window.decorView).apply {
      hide(WindowInsetsCompat.Type.systemBars())
      systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
    // Overnight behaviour: dark mode → don't show photos, just blank. Night-clock mode → fall
    // through and render the dimmed flip clock instead.
    val config = ScreensaverConfig.load(this)
    builtFrom = config
    val overnight = OvernightFrame.of(SleepScheduler.isOvernightNow(this), config.overnightNightClock,
        config.nightClockTone)
    nightClock = overnight.nightClock
    overnightMode = overnight
    if (overnight == OvernightFrame.SLEEP) {
      SleepScheduler.darkenForWindow(this)
      finish()
      return
    }
    if (nightClock) Log.i(TAG, "overnight frame: $overnight")

    val construction = FramePerformanceCapture.beginSlideshowWork(SlideshowWorkStage.CONTROLLER_CONSTRUCTION)
    try {
      // The "Night photo" colour keeps dim warm photos up overnight instead of a clock on black.
      val nightPhoto = overnight == OvernightFrame.NIGHT_PHOTO
      // The welcome note shows once per launch: a recreate (rotation) must not show it again.
      frame = PhotoFrameController(this, showWelcome = savedInstanceState == null &&
          intent.getBooleanExtra(EXTRA_SHOW_WELCOME, false),
          interactivePreview = !intent.getBooleanExtra(EXTRA_LAUNCH_DISMISS_APP, false) && !nightClock,
          nightClockOnly = nightClock && !nightPhoto, overnightNightPhoto = nightPhoto)
    } finally { construction?.finish() }
    // Only the screensaver-continuation launch (DreamPolicy's force-wake handoff) honours the
    // "open when dismissed" choice — to the user that frame IS the screensaver, so a tap must
    // behave like PhotoDreamService's tap (issue #146). Deliberate on-demand starts (settings
    // preview, face picker, header button, MQTT command) keep returning to where they came from.
    // The night clock never launches anything — a 3am tap should just hand back, dark.
    launchDismissOnExit = intent.getBooleanExtra(EXTRA_LAUNCH_DISMISS_APP, false) && !nightClock
    frame.interactivePreview = !launchDismissOnExit && !nightClock
    frame.onExit = {
      Log.i(TAG, "onExit (tap) -> finish(), launchDismiss=$launchDismissOnExit")
      // The user tapped the frame: they're unambiguously here. Without this the continuation
      // frame leaves PresenceHub stuck on DREAMING (finishing an Activity fires no dream-stop),
      // so MQTT screen/state reported "dreaming" forever after the ~2-min handoff (issue #103).
      PresenceHub.onInteraction(this)
      // Daytime exits that don't land on Home (a chosen app, Settings behind a preview) must end the idle
      // session too: only Home's onResume cancelled it, so the screen went dark mid-use (found 2026-12-05).
      if (!nightClock) SleepScheduler.onReturnedToApp(this)
      if (launchDismissOnExit) ScreensaverDismiss.launchChosenApp(this)
      finish()
    }
    nightBrightness = NightWindowBrightness(this, window)
    frame.onNightClockChanged = { night ->
      nightBrightness?.setNight(night, ScreensaverConfig.load(this@PhotoFramePreviewActivity).nightClockBrightness)
    }

    if (nightClock) {
      // Bedside clock: force the screen on for the window and dim it to a soft glow. Brightness is
      // window-scoped, so it restores automatically when this activity finishes (tap, or window end).
      window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    } else {
      applyKeepScreenOn()
      // Debug preview harness: render an arbitrary face (mantelframe WidgetConfig shape) instead
      // of the classic one, for fast on-device iteration. The face JSON is passed base64-encoded
      // ("face_b64") to survive adb's shell quoting; plain "face_json" is also accepted. Only the
      // debug build exports this activity (src/debug/AndroidManifest.xml), so it's a no-op in
      // release where the extra can't be supplied.
      val faceJson =
          intent?.getStringExtra("face_b64")?.let {
            runCatching { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT)) }
                .getOrNull()
          } ?: intent?.getStringExtra("face_json")
      faceJson?.let { json ->
        runCatching { frame.faceOverride = Face.fromJson("preview", org.json.JSONObject(json)) }
            .onFailure { android.util.Log.w("FacePreview", "face parse failed", it) }
      }
    }

    setContentView(frame.view)
    addContentView(RoomLookFrameLine.view(this), RoomLookFrameLine.layoutParams(this))
    // The "Hey Jarvis" listening indicator is the bottom-end tap-to-talk orb ([JarvisOrbView], shown here dimmed),
    // which breathes a ring while listening — so the frame no longer draws a separate ember dot.
    ImmortalDreamNavigation.attached(this)
    DreamFrameCover.observe(onDreamCover)
    frame.onFirstPhoto = onDreamCover
    frame.start()
    screenReceiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) { updateHostVisibility() }
    }
    androidx.core.content.ContextCompat.registerReceiver(this, screenReceiver,
        IntentFilter().apply {
          addAction(Intent.ACTION_SCREEN_ON)
          addAction(Intent.ACTION_SCREEN_OFF)
        }, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
    settingsReceiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) { onScreensaverSettingsChanged() }
    }
    androidx.core.content.ContextCompat.registerReceiver(this, settingsReceiver,
        IntentFilter(ScreensaverSettingsChanges.ACTION), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)

    if (nightClock) {
      // The clock stays up all window (no idle screen-off); just watch for the window to end.
      nightWatch.post(nightWatchTick)
    } else {
      // A screensaver session is running: start (or keep) the idle screen-off countdown.
      SleepScheduler.onScreensaverStarted(this)
      if (DreamPolicy.hasBattery(this)) {
        powerReceiver =
            object : BroadcastReceiver() {
              override fun onReceive(c: Context, intent: Intent) {
                applyKeepScreenOn()
              }
            }
        registerReceiver(
            powerReceiver,
            IntentFilter().apply {
              addAction(Intent.ACTION_POWER_CONNECTED)
              addAction(Intent.ACTION_POWER_DISCONNECTED)
            })
      }
    }
  }

  // singleTask relaunch onto a live frame (most commonly DreamPolicy's force-wake continuation
  // when this instance survived under the dream) lands here, not onCreate. Re-derive the
  // dismiss behaviour from the fresh intent — last launch wins, matching what onCreate would
  // have decided — and log it, so a reused instance is visible in a logcat capture.
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    if (!isFinishing && ScreenOwner.reclaim(this)) return
    val config = ScreensaverConfig.load(this)
    val now = OvernightFrame.of(SleepScheduler.isOvernightNow(this), config.overnightNightClock, config.nightClockTone)
    when (OvernightRelaunch.of(overnightMode, now)) {
      OvernightRelaunch.SLEEP -> { Log.i(TAG, "onNewIntent: overnight is dark now -> sleep"); SleepScheduler.darkenForWindow(this); finish(); return }
      OvernightRelaunch.RECREATE -> { Log.i(TAG, "onNewIntent: overnight $overnightMode -> $now, rebuilding"); recreate(); return }
      OvernightRelaunch.KEEP -> Unit
    }
    launchDismissOnExit = intent.getBooleanExtra(EXTRA_LAUNCH_DISMISS_APP, false) && !nightClock
    frame.updatePreviewInteraction(!launchDismissOnExit && !nightClock)
    Log.i(TAG, "onNewIntent (reused instance): launchDismiss=$launchDismissOnExit")
  }

  // Back used to finish() directly, skipping onExit: PresenceHub stayed on "dreaming" (issue #103's symptom)
  // and "open when dismissed" was ignored (found 2026-12-05). The in-window overlay already routes Back there.
  @Suppress("OVERRIDE_DEPRECATION")
  override fun onBackPressed() {
    val exit = if (::frame.isInitialized) frame.onExit else null
    if (exit != null) exit() else @Suppress("DEPRECATION") super.onBackPressed()
  }

  override fun onStart() {
    super.onStart()
    hostStarted = true
    HomeEditSession.frameShown()
    // Counted like the dream window: its photos and textures are dropped 4 s after it goes.
    CcGpuTrim.instance.started()
    updateHostVisibility()
  }

  override fun onResume() {
    super.onResume()
    // Back on the frame (Jarvis's card closed over it, a call handed back): the handoff is over, as on Home. Only Home
    // cleared it, so a wake heard on the frame left the bridge set for hours (2026-12-06).
    if (!JarvisHandoff.isPreparing(this)) DreamPolicy.clearBridge(this)
    reportNextFrame()
  }

  /**
   * Tells a starting dream waiting to hand over ([DreamHandover]) once this window's next frame reaches the screen,
   * so the dream can go without a gap. Behind the dream this is the matte the frame starts on.
   */
  private fun reportNextFrame() {
    window.decorView.doOnAttach { decor ->
      val drawn = Runnable { decor.post { ImmortalDreamNavigation.previewFrameDrawn(this) } }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && decor.isHardwareAccelerated) {
        decor.viewTreeObserver.registerFrameCommitCallback(drawn)
        decor.invalidate()
      } else {
        decor.post(drawn)
      }
    }
  }

  override fun onPause() {
    if (this::frame.isInitialized) {
      frame.retainVideoPosition()
      // Only when the frame is actually exiting (tap/dismiss -> finish()), pause the engine BEFORE
      // the surface is yielded to Home. Otherwise the WebView slideshow keeps compositing through
      // the handoff (WebViewFunctor::drawGl ~35 ms), stalling the main thread ~100 ms waiting on the
      // departing frame. Mirrors PhotoDreamService.pauseFrameIfReady() ("freeze the last photo until
      // window removal"): setHostActive(false) pauses window.immortalSlideshow + WebView.onPause()
      // and holds the last photo, so there is no black flash. Gated strictly on isFinishing so a
      // transient pause (Jarvis orb overlay, a permission dialog) keeps rendering.
      if (isFinishing) {
        Log.i(TAG, "onPause while finishing: pausing frame before surface handoff")
        frame.setHostActive(false)
      }
    }
    super.onPause()
  }

  override fun onStop() {
    hostStarted = false
    updateHostVisibility()
    CcGpuTrim.instance.stopped()
    super.onStop()
  }

  private fun updateHostVisibility() {
    if (!this::frame.isInitialized) return
    // Leaving: onPause froze the last photo for the handoff; the dream going away meanwhile must not wake it.
    if (isFinishing && hostStarted) return
    val power = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
    val visible = DreamFrameCover.hostActive(hostStarted, power.isInteractive, frame.photoShown)
    nightBrightness?.setActive(visible)
    frame.setHostActive(visible)
    // The panel came back on over this frame: a tap at night, or after the idle screen-off.
    if (visible && !nightClock) window.decorView.post { if (hostStarted) SleepScheduler.onFrameLit(this) }
  }

  private fun onScreensaverSettingsChanged() {
    if (isFinishing) return
    if (!nightClock) applyKeepScreenOn()
    val fresh = ScreensaverConfig.load(this)
    val built = builtFrom ?: return
    val mode = OvernightFrame.of(SleepScheduler.isOvernightNow(this), fresh.overnightNightClock, fresh.nightClockTone)
    // "Night photo" and the clock colours are different frames, chosen when this one was built.
    val nightModeChanged = overnightMode.nightClock && mode.nightClock && mode != overnightMode
    if (!nightModeChanged && !ScreensaverSettingsChanges.needsRebuild(built, fresh)) return
    Log.i(TAG, "screensaver settings changed while showing -> rebuilding the frame")
    recreate()
  }

  private fun applyKeepScreenOn() {
    val cfg = ScreensaverConfig.load(this)
    val keep =
        DreamPolicy.holdScreenOn(
            mode = cfg.presenceMode,
            hasBattery = DreamPolicy.hasBattery(this),
            batterySaver = cfg.batterySaver,
            powered = DreamPolicy.isPowered(this),
        )
    if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
  }

  // Feed all touches to the controller's gesture detector (tap = exit, horizontal swipe = prev/next) at the window
  // level for reliability — EXCEPT a gesture that starts on the Jarvis orb, which must reach the orb (open Jarvis)
  // rather than dismiss the frame. Latched on DOWN so the whole tap routes consistently to the view tree.
  private var orbGesture = false

  override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
      SleepScheduler.onInteraction(this)
      orbGesture = JarvisOrbHost.orbFor(this)?.hitsScreen(ev.rawX, ev.rawY) == true
    }
    if (orbGesture) {
      val handled = super.dispatchTouchEvent(ev)
      if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) orbGesture = false
      return handled
    }
    if (frame.dispatchViewerControls(ev)) return true
    frame.onTouch(ev)
    return true
  }

  override fun onDestroy() {
    ImmortalDreamNavigation.detached(this)
    DreamFrameCover.stopObserving(onDreamCover)
    powerReceiver?.let { runCatching { unregisterReceiver(it) } }
    screenReceiver?.let { runCatching { unregisterReceiver(it) } }
    settingsReceiver?.let { runCatching { unregisterReceiver(it) } }
    nightWatch.removeCallbacks(nightWatchTick)
    nightBrightness?.close()
    nightBrightness = null
    // Heavy teardown (WebView.destroy(), executor shutdown, bitmap release) stays here in onDestroy,
    // i.e. OFF the wake->Home handoff critical path — Home has already resumed by now. The engine was
    // already paused in onPause (while finishing), so nothing costly runs during the handoff itself.
    if (this::frame.isInitialized) frame.stop()
    super.onDestroy()
  }

  companion object {
    private const val TAG = "ImmortalFrame"

    /** When true, the launched frame shows the welcome-back overlay (presence-triggered starts). */
    const val EXTRA_SHOW_WELCOME = "show_welcome"

    /**
     * When true, a tap-to-dismiss honours the "open when dismissed" target ([ScreensaverDismiss]).
     * Set only by [DreamPolicy]'s screensaver-continuation relaunch — on-demand previews keep the
     * plain finish-back-to-caller behaviour.
     */
    const val EXTRA_LAUNCH_DISMISS_APP = "launch_dismiss_app"

  }
}
