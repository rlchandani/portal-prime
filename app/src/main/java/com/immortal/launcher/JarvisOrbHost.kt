/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Shows the tap-to-talk [JarvisOrbView] on the launcher's own surfaces (Home and the screensaver).
 *
 * It adds the orb View into the Activity's content frame, but in [onActivityResumed] — NOT [onActivityCreated]. Timing
 * is the whole trick: added in onCreate, the orb is buried because Home and the screensaver attach their own content
 * (Compose root, photo-frame surface, chrome) to the same frame *afterwards*, so those later siblings draw over the
 * orb and steal its touches. Added on resume — once the Activity's content is already in place — the orb is the LAST
 * child of `android.R.id.content`, so it draws on top and is hit-tested first. A plain Canvas View is used (not a
 * ComposeView, which doesn't composite this way, and not a WindowManager sub-window, whose decor token is null at
 * resume → BadTokenException), matching the proven [FrameListeningDot] recipe.
 *
 * Added once per Activity instance (guarded by [shown]) and dropped on destroy; the View itself tears down with the
 * Activity's content, so there is no window to leak. Over the screensaver it is dimmed, staying visible and tappable
 * without first waking the frame.
 */
internal object JarvisOrbHost : Application.ActivityLifecycleCallbacks {
  private const val TAG = "JarvisOrbHost"

  /** The orb added for each launcher Activity instance, so it is attached only once per instance. */
  private val shown = mutableMapOf<Activity, JarvisOrbView>()

  fun install(application: Application) = application.registerActivityLifecycleCallbacks(this)

  /** The orb currently shown for [activity], if any — so a host (e.g. the screensaver) can route taps to it. */
  fun orbFor(activity: Activity): JarvisOrbView? = shown[activity]

  override fun onActivityResumed(activity: Activity) {
    if (activity !is ComponentActivity || !wantsOrb(activity)) return
    // Already attached for this instance: keep it on top (Home may add content on later resumes) and stop.
    shown[activity]?.let { it.bringToFront(); return }
    val dimmed = activity is PhotoFramePreviewActivity
    runCatching {
      val view = JarvisOrbView(activity, dimmed)
      activity.addContentView(view, orbLayoutParams(activity))
      view.bringToFront()
      shown[activity] = view
      Log.i(JarvisOrbView.TAG, "orb attached to ${activity.javaClass.simpleName} (dimmed=$dimmed)")
      activity.lifecycleScope.launch {
        // The orb breathes while the detector is listening ([listening] stays true across the always-on passive
        // session) — the continuous "I'm listening" pulse. This is intentional, not a bug: do NOT narrow it to
        // [engaged]; that silently removes the pulse (regression, 2026-11-27).
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
          HearthpaneWake.listening.collect { view.setListening(it) }
        }
      }
      activity.lifecycleScope.launch {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
          com.immortal.launcher.jarvis.wake.WakeMute.current(activity)
          com.immortal.launcher.jarvis.wake.WakeMute.mutedUntil.collectLatest { until ->
            val now = System.currentTimeMillis()
            view.setMuted(com.immortal.launcher.jarvis.wake.WakeMute.isMuted(until, now))
            // A timed mute ends by itself: un-mark the orb at that moment (Long.MAX_VALUE never ends).
            if (until != Long.MAX_VALUE && until > now) { kotlinx.coroutines.delay(until - now); view.setMuted(false) }
          }
        }
      }
    }.onFailure { Log.w(TAG, "could not attach the Jarvis orb to ${activity.javaClass.simpleName}", it) }
  }

  override fun onActivityDestroyed(activity: Activity) {
    shown.remove(activity)
  }

  /** The orb's box in the bottom-end corner of the content frame. The orb is drawn into the corner of this box. */
  private fun orbLayoutParams(activity: Activity): FrameLayout.LayoutParams {
    val density = activity.resources.displayMetrics.density
    val box = (JarvisOrbView.BOX_DP * density).toInt()
    val inset = (JarvisOrbView.INSET_DP * density).toInt()
    return FrameLayout.LayoutParams(box, box, Gravity.BOTTOM or Gravity.END)
        .apply { setMargins(0, 0, inset, inset) }
  }

  /** The launcher's own surfaces: Home and the screensaver. Settings and transient dialogs do not carry the orb. */
  private fun wantsOrb(activity: Activity): Boolean =
      activity is HomeActivity || activity is PhotoFramePreviewActivity

  override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
  override fun onActivityStarted(activity: Activity) = Unit
  override fun onActivityPaused(activity: Activity) = Unit
  override fun onActivityStopped(activity: Activity) = Unit
  override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
