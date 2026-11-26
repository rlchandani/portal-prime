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
import androidx.compose.ui.platform.ComposeView
import com.immortal.launcher.ui.theme.PortalPrimeTheme

/**
 * Shows the tap-to-talk [JarvisTriggerOrb] on every launcher surface, from one place instead of being copied into
 * each screen. It adds a small [ComposeView] into the Activity's content frame — the same seam [FrameListeningDot]
 * uses for the photo frame's ember dot — sized to just the orb's touch box and pinned bottom-end, so the rest of the
 * screen keeps receiving touches untouched.
 *
 * It rides on top of the launcher's own surfaces (Home) and the screensaver ([PhotoFramePreviewActivity]), which are
 * exactly where [com.immortal.launcher.jarvis.wake.HearthpaneWake] listens, so the orb extends that mechanism rather
 * than competing with it. Over the screensaver it is dimmed, staying visible and tappable without first waking the
 * frame.
 */
internal object JarvisOrbHost : Application.ActivityLifecycleCallbacks {
  private const val TAG = "JarvisOrbHost"

  fun install(application: Application) = application.registerActivityLifecycleCallbacks(this)

  /** Added once per Activity instance, after its own setContentView has run (so the ViewTree owners are in place). */
  override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
    if (activity !is ComponentActivity || !wantsOrb(activity)) return
    val dimmed = activity is PhotoFramePreviewActivity
    runCatching {
      val view = ComposeView(activity).apply {
        setContent { PortalPrimeTheme { JarvisTriggerOrb(dimmed = dimmed) } }
      }
      activity.addContentView(view, layoutParams(activity))
    }.onFailure { Log.w(TAG, "could not attach the Jarvis orb to ${activity.javaClass.simpleName}", it) }
  }

  /** The launcher's own surfaces: Home and the screensaver. Settings and transient dialogs do not carry the orb. */
  private fun wantsOrb(activity: Activity): Boolean =
      activity is HomeActivity || activity is PhotoFramePreviewActivity

  private fun layoutParams(activity: Activity): FrameLayout.LayoutParams {
    val density = activity.resources.displayMetrics.density
    val box = (JarvisOrbStyle.Box.value * density).toInt()
    val inset = (JarvisOrbStyle.INSET_DP * density).toInt()
    return FrameLayout.LayoutParams(box, box, Gravity.BOTTOM or Gravity.END)
        .apply { setMargins(0, 0, inset, inset) }
  }

  override fun onActivityStarted(activity: Activity) = Unit
  override fun onActivityResumed(activity: Activity) = Unit
  override fun onActivityPaused(activity: Activity) = Unit
  override fun onActivityStopped(activity: Activity) = Unit
  override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
  override fun onActivityDestroyed(activity: Activity) = Unit
}
