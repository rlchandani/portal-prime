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
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import kotlinx.coroutines.launch

/**
 * Shows the tap-to-talk [JarvisOrbView] on every launcher surface, from one place instead of being copied into each
 * screen. It adds the orb View into the Activity's content frame — the exact seam [FrameListeningDot] uses for the
 * photo frame's ember dot (a plain Canvas View, which draws and is hit-tested reliably; a ComposeView there is
 * occluded by Home's own content). Sized to just the orb's box and pinned bottom-end, so the rest of the screen keeps
 * receiving touches untouched.
 *
 * It rides on Home and the screensaver ([PhotoFramePreviewActivity]) — exactly where
 * [com.immortal.launcher.jarvis.wake.HearthpaneWake] listens — so the orb extends that mechanism, breathing a ring
 * while the wake word is being heard. Over the screensaver it is dimmed, staying visible and tappable without first
 * waking the frame.
 */
internal object JarvisOrbHost : Application.ActivityLifecycleCallbacks {
  private const val TAG = "JarvisOrbHost"

  fun install(application: Application) = application.registerActivityLifecycleCallbacks(this)

  /** Added once per Activity instance, after its own setContentView has run. */
  override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
    if (activity !is ComponentActivity || !wantsOrb(activity)) return
    val dimmed = activity is PhotoFramePreviewActivity
    runCatching {
      val view = JarvisOrbView(activity, dimmed)
      activity.addContentView(view, JarvisOrbView.layoutParams(activity))
      view.bringToFront()
      Log.i(JarvisOrbView.TAG, "orb attached to ${activity.javaClass.simpleName} (dimmed=$dimmed)")
      activity.lifecycleScope.launch {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
          HearthpaneWake.listening.collect { view.setListening(it) }
        }
      }
    }.onFailure { Log.w(TAG, "could not attach the Jarvis orb to ${activity.javaClass.simpleName}", it) }
  }

  /** The launcher's own surfaces: Home and the screensaver. Settings and transient dialogs do not carry the orb. */
  private fun wantsOrb(activity: Activity): Boolean =
      activity is HomeActivity || activity is PhotoFramePreviewActivity

  override fun onActivityStarted(activity: Activity) = Unit
  override fun onActivityResumed(activity: Activity) = Unit
  override fun onActivityPaused(activity: Activity) = Unit
  override fun onActivityStopped(activity: Activity) = Unit
  override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
  override fun onActivityDestroyed(activity: Activity) = Unit
}
