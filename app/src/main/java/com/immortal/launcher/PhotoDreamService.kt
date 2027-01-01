/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.service.dreams.DreamService
import android.util.Log
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import java.lang.ref.WeakReference

/**
 * Native photo-frame screensaver. Reproduces the stock Portal idle screen
 * (clock / battery / date / weather over a full-screen photo feed) without
 * touching Meta's APK. Set as the screensaver via
 * `settings put secure screensaver_components <pkg>/.PhotoDreamService`.
 *
 * All UI/logic lives in [PhotoFrameController], shared with
 * [PhotoFramePreviewActivity].
 */
class PhotoDreamService : DreamService() {
  private lateinit var frame: PhotoFrameController
  private var pinnedOrigin = false
  private var frameStopped = false
  /** This dream window is counted in [CcGpuTrim] (balanced across attach and detach). */
  private var gpuCounted = false
  private var lostPanelShown = false
  private var nightBrightness: NightWindowBrightness? = null
  private var handover: DreamHandover? = null

  override fun onWindowAttributesChanged(attrs: WindowManager.LayoutParams) {
    super.onWindowAttributesChanged(attrs)
    val dreamWindow = window ?: return
    val decor = dreamWindow.decorView
    // DreamService's callback is empty on Android 9/10; unlike Activity, setting
    // Window.attributes alone never delivers our brightness ramp to WindowManager.
    // Attribute changes also occur before attach, when no system view exists yet.
    if (decor.isAttachedToWindow) dreamWindow.windowManager.updateViewLayout(decor, attrs)
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    // A dream on a cold process: presence listeners (Music follows you, Who's there) must exist.
    DeferredStartup.ensureStarted()
    frameStopped = false
    lostPanelShown = false
    pinnedOrigin = PinnedAppScreensaver.hasPin()
    ImmortalDreamNavigation.attached(this)
    PinnedAppScreensaver.nativeDreamAttached()
    // The system started a dream over a ringing alarm: leave at once, before any photo is drawn.
    ScreenOwner.waking()?.let { owner ->
      Log.i(TAG, "attached: ${owner.log}; ending the dream")
      finish()
      return
    }
    IntercomFrame.came()
    // Counted like a Control Center window: its photos and textures are dropped 4 s after it goes.
    if (!gpuCounted) { gpuCounted = true; CcGpuTrim.instance.started() }
    // DreamService installs Android's separate Dream window animation. It can keep a
    // departing photo surface over the already-resumed Home. Reveal the retained task
    // directly; slideshow motion remains owned by PhotoFrameController.
    window?.setWindowAnimations(0)
    Log.i(TAG, "attached: dream starting; windowAnimations=${window?.attributes?.windowAnimations}")
    // Interactive so we receive touch and can exit on tap (verified on device).
    // Fullscreen for an immersive frame — tap-to-exit is the way out.
    isInteractive = true
    isFullscreen = true
    isScreenBright = true
    // A DreamService window is NOT hardware-accelerated by default, and a WebView renders BLANK
    // without HW acceleration — which is why the new WebView engine showed nothing here (only the
    // software-rendered clock overlay) while the preview Activity worked. Force it on so the engine
    // paints. (The classic ImageView renderer worked either way — ImageViews render in software.)
    window?.setFlags(
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
    // "Hey Jarvis" is deaf behind a dream: when the frame would hold the screen anyway, the frame Activity takes
    // over now (first frame), not at the Portal's force-wake ~2 minutes in. Otherwise the dream shows it as before.
    val handover = DreamHandover(this, finishDream = { finish() }, fallBack = ::startFrame)
    this.handover = handover
    val decision = handover.decide(pinnedOrigin)
    Log.i(TAG, "attached: ${DreamHandoverPolicy.log(decision)}")
    if (decision == DreamHandoverPolicy.Decision.HandOver && handover.begin()) {
      // Only the matte the frame starts on: the Activity's own start draws the first photo and its fade.
      setContentView(FrameLayout(this).apply { setBackgroundColor(SlideshowStage.MATTE) })
      return
    }
    startFrame()
  }

  /** This window's own brightness, below 0 to follow the system's. */
  internal val windowBrightness: Float
    get() = window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE

  /**
   * Hands the screen to the frame Activity for one press of the room picture's button ([RoomLookOverDream]); nothing else
   * may ask. The dream ends on that Activity's first frame, which may be only its background colour: its first photo comes
   * later, so a short blank can show. If it never draws, the photos here stay. False when the dream stays.
   */
  internal fun handOverForPress(): Boolean {
    if (frameStopped || !this::frame.isInitialized || handover?.running == true) return false
    val next = DreamHandover(this, finishDream = { finish() }, fallBack = {},
        wakeBridgeMs = DreamHandoverTiming.PRESS_WAKE_BRIDGE_MS)
    val decision = next.decideForPress(pinnedOrigin)
    Log.i(TAG, "press: ${DreamHandoverPolicy.log(decision)}")
    if (decision != DreamHandoverPolicy.Decision.HandOver || !next.begin()) return false
    handover = next
    return true
  }

  /** The press waited long enough: a frame that draws later no longer ends this dream. */
  internal fun giveUpHandover() { handover?.cancel() }

  /** The dream shows the frame itself: no handover, or the handover's Activity never drew. */
  private fun startFrame() {
    if (frameStopped || this::frame.isInitialized) return
    frame = PhotoFrameController(this)
    nightBrightness = window?.let { NightWindowBrightness(this, it).also { brightness -> brightness.setActive(true) } }
    frame.onNightClockChanged = { night ->
      nightBrightness?.setNight(night, ScreensaverConfig.load(this@PhotoDreamService).nightClockBrightness)
    }
    frame.onExit = {
      exitPinnedDream(
          pinnedOrigin = pinnedOrigin,
          pinnedNow = PinnedAppScreensaver.hasPin(),
          admitPinnedReturn = PinnedAppScreensaver::nativeDreamTapped,
          showLostSession = ::showLostSession,
          launchConfiguredApp = {
            DreamPolicy.userExitAt = System.currentTimeMillis()
            ScreensaverDismiss.launchChosenApp(this)
          },
          retireContinuation = {
            DreamPolicy.userExitAt = System.currentTimeMillis()
            val retired = ImmortalDreamNavigation.dismissContinuationForTap(this)
            Log.i(TAG, "onExit: retained continuation retired=$retired")
          },
          finishDream = {
            Log.i(TAG, "onExit (tap) -> finish()")
            DreamPolicy.userExitAt = System.currentTimeMillis()
            // Whatever was in front before the dream is in use again, and it may not be Home.
            SleepScheduler.onReturnedToApp(this)
            pauseFrameIfReady()
            finish()
          },
      )
    }
    val root = frame.view
    // Tap dismisses, horizontal swipe changes photo (handled by the controller).
    // Touch events are logged so spurious/phantom touches that end the dream are
    // visible in logcat (they masquerade as a user tap otherwise).
    root.setOnTouchListener { _, ev ->
      Log.i(TAG, "touch action=${ev.actionMasked} x=${ev.x} y=${ev.y}")
      frame.onTouch(ev)
      true
    }
    setContentView(root)
    addContentView(RoomLookFrameLine.view(this), RoomLookFrameLine.layoutParams(this))
    window?.let { FramePerformanceCapture.track(it, "PhotoDreamService") }
    DreamFrameCover.shown(this)
    frame.start()
  }

  override fun onDreamingStarted() {
    super.onDreamingStarted()
    Log.i(TAG, "onDreamingStarted")
    // The system broadcast may precede a cold process start; the owned callback is authoritative.
    PresenceHub.onDreamStarted(this)
    // A screensaver session is running: start (or keep) the idle screen-off countdown.
    SleepScheduler.onScreensaverStarted(this)
  }

  override fun onDreamingStopped() {
    Log.i(TAG, "onDreamingStopped")
    handover?.cancel()
    pauseFrameIfReady()
    super.onDreamingStopped()
    DreamPolicy.onImmortalDreamingStopped(this, pinnedOrigin)
  }

  override fun onWakeUp() {
    Log.i(TAG, "onWakeUp (system or finish())")
    pauseFrameIfReady()
    super.onWakeUp()
  }

  override fun onDetachedFromWindow() {
    handover?.cancel()
    handover = null
    ImmortalDreamNavigation.detached(this)
    DreamFrameCover.gone(this)
    PinnedAppScreensaver.nativeDreamDetached()
    Log.i(TAG, "detached: dream ending")
    window?.let { FramePerformanceCapture.untrack(it) }
    stopFrameOnce()
    super.onDetachedFromWindow()
    if (gpuCounted) { gpuCounted = false; CcGpuTrim.instance.stopped() }
  }

  private fun showLostSession() {
    if (lostPanelShown || !this::frame.isInitialized) return
    lostPanelShown = true
    val root = frame.view as FrameLayout
    root.setOnTouchListener(null)
    root.addView(pinnedSessionLostPanel(this) {
      openApprovedHomeTab(ApprovedLauncherTab.HOME)
    }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    stopFrameOnce()
  }

  /** Freeze the last photo until window removal; clearing bitmaps here would flash black. */
  private fun pauseFrameIfReady() {
    nightBrightness?.setActive(false)
    if (!frameStopped && this::frame.isInitialized) frame.setHostActive(false)
  }

  private fun stopFrameOnce() {
    nightBrightness?.close()
    nightBrightness = null
    if (!frameStopped && this::frame.isInitialized) {
      frameStopped = true
      frame.onExit = null
      frame.stop()
    }
  }

  private companion object {
    const val TAG = "ImmortalDream"
  }
}

/** Main-thread bridge for Immortal's Dream and preview; never a system/Meta screensaver. */
internal object ImmortalDreamNavigation {
  private var active = WeakReference<PhotoDreamService>(null)
  private var preview = WeakReference<PhotoFramePreviewActivity>(null)

  fun attached(service: PhotoDreamService) { active = WeakReference(service) }

  fun detached(service: PhotoDreamService) {
    if (active.get() === service) active.clear()
  }

  fun attached(activity: PhotoFramePreviewActivity) { preview = WeakReference(activity) }

  fun detached(activity: PhotoFramePreviewActivity) {
    if (preview.get() === activity) preview.clear()
  }

  /** A starting dream waiting for the frame Activity's first frame ([DreamHandover]). */
  private var previewFrameWaiter: (() -> Unit)? = null

  fun awaitPreviewFrame(onDrawn: () -> Unit) { previewFrameWaiter = onDrawn }

  fun cancelPreviewFrameWait(onDrawn: () -> Unit) {
    if (previewFrameWaiter === onDrawn) previewFrameWaiter = null
  }

  /** The frame Activity committed a frame to the screen (under the dream while one covers it). */
  fun previewFrameDrawn(activity: PhotoFramePreviewActivity) {
    if (preview.get() !== activity) return
    val waiter = previewFrameWaiter ?: return
    previewFrameWaiter = null
    waiter()
  }

  /** Called on main by navigation admission; only Immortal registers here. */
  fun hasOwnedSurface(): Boolean = active.get() != null || preview.get() != null || PinnedAppScreensaver.hasFrame()

  /** Our own dream, while its window is there. Never another app's screensaver, nor the frame Activity. */
  fun showing(): PhotoDreamService? = active.get()

  /** A tap ends the screensaver session, including a continuation retained under this Dream. */
  fun dismissContinuationForTap(service: PhotoDreamService): Boolean {
    if (active.get() !== service) return false
    val continuation = preview.get()?.takeIf { it.isScreensaverContinuation } ?: return false
    preview.clear()
    // Clear ownership and suppress recovery before finish can deliver lifecycle callbacks.
    DreamPolicy.userExitAt = System.currentTimeMillis()
    continuation.finish()
    return true
  }

  /** Ends a running dream for an alarm ([ScreenOwner.makeWay]); the frame Activity stays below the ring screen. */
  fun endDream() { active.get()?.finish() }

  fun dismissForNavigation(): Boolean {
    val service = active.get()
    val activity = preview.get()
    val hadOverlay = PinnedAppScreensaver.hasFrame()
    val overlay = PinnedAppScreensaver.frameContext() // gone after the release
    PinnedAppScreensaver.release()
    if (service == null && activity == null && !hadOverlay) return false
    active.clear()
    preview.clear()
    // Clear ownership and mark intent before either surface's asynchronous exit callbacks.
    // A cold Home may be in another task; bringing it forward cannot clear that preview's stack.
    DreamPolicy.userExitAt = System.currentTimeMillis()
    service?.finish()
    activity?.finish()
    // What opens now is in use. Housekeeping only: it must never stop the navigation.
    (service ?: activity ?: overlay)?.let { context -> runCatching { SleepScheduler.onReturnedToApp(context) } }
    return true
  }
}
