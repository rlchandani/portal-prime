/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Watches for the system top bar being revealed (immortal hides it by default; the OS shows it
 * transiently on a swipe-down) and tells [QuickBar] to show/hide the quick-button cluster in
 * sync. This is the only way to detect the reveal on the Portal — an overlay can't observe it
 * (insets don't change for sticky-immersive transient bars; verified by spike), but an
 * accessibility service sees a top-of-screen TYPE_SYSTEM window appear/disappear.
 *
 * Not enabled by provisioning. A feature that needs it self-enables it via
 * [SettingsGuard.reconcileBarWatch] — the quick-button cluster or the phone remote — and it's a
 * no-op until one of them is turned on. (Both share this one service, so neither disables it while
 * the other still needs it.)
 */
class BarWatchService : AccessibilityService() {
  private var pinnedFrame: PinnedAppFrameHost? = null

  override fun onServiceConnected() {
    QuickBar.attach(this) // host the cluster as a TYPE_ACCESSIBILITY_OVERLAY (renders on the bar)
    RemoteInput.register(this) // let the phone-remote routes drive input through us
    RemoteCursor.attach(this) // host the remote touchpad's on-TV pointer overlay
    NotificationOverlay.attach(this) // host MQTT-notify toasts (see MqttPublisher.handleNotify)
    DinnerCardOverlay.attach(this) // host Call everyone cards (see DinnerCall)
    IntercomOnAirOverlay.attach(this) // host the "… is listening to this room" banner (see IntercomAsk)
    FollowMeCardOverlay.attach(this) // host "Music follows you" cards (see MusicFollowMe)
    TimerDoneOverlay.attach(this) // host "Timer done" cards (see SharedTimerPresenter)
    DoorbellCardOverlay.attach(this) // host doorbell camera cards (see DoorbellPresenter)
    ControlCenterBanners.attach(this) // host Control Center alert banners (see ControlCenterBanners)
    pinnedFrame = PinnedAppFrameHost(this).also { PinnedAppScreensaver.attach(it) }
    // getWindows() can block for five seconds while Android is still creating Home's first
    // window. Both observations query it, so doing them here delays that very window by ten
    // seconds on Portal. TYPE_WINDOWS_CHANGED below supplies the initialized snapshot; keep
    // this connection callback limited to attaching owners and remote input surfaces.
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
      RemoteInput.portalHomeWindowChanged()
      updateBar()
      PinnedAppScreensaver.windowsChanged()
    }
  }

  override fun onUnbind(intent: android.content.Intent?): Boolean {
    pinnedFrame?.let {
      PinnedAppScreensaver.detach(it)
      it.close()
    }
    pinnedFrame = null
    QuickBar.detach()
    RemoteInput.unregister()
    RemoteCursor.detach()
    NotificationOverlay.detach()
    DinnerCardOverlay.detach(this) // Call everyone card held; back on the next bind (see OverlayHold)
    IntercomOnAirOverlay.detach(this) // redrawn from IntercomAsk.onAir on the next bind
    FollowMeCardOverlay.detach(this) // Music-follows-you surface held; back on the next bind
    TimerDoneOverlay.detach()
    DoorbellCardOverlay.detach(this) // held; back on the next bind (see OverlayHold)
    ControlCenterBanners.detach(this) // real alerts held; back on the next bind
    return super.onUnbind(intent)
  }

  override fun onInterrupt() {}

  private fun updateBar() {
    val ws = runCatching { windows }.getOrNull() ?: return
    try {
      val dm = resources.displayMetrics
      val r = Rect()
      // The status/top bar is a TYPE_SYSTEM window pinned to the top edge, spanning most of the
      // width and only a sliver tall — distinct from full-height system windows.
      val barShown =
          ws.any { w ->
            if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) return@any false
            w.getBoundsInScreen(r)
            r.top <= 0 && r.width() >= dm.widthPixels / 2 && r.height() in 1..(dm.heightPixels / 4)
          }
      QuickBar.setBarVisible(barShown)
    } finally {
      // Android 9/10 pools these objects. Release the entire acquired list, including windows
      // skipped by any's short circuit and windows left after a stale-window exception.
      @Suppress("DEPRECATION")
      ws.forEach { it.recycle() }
    }
  }
}
