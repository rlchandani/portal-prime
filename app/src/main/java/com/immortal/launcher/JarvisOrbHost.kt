/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.Activity
import android.app.Application
import android.graphics.PixelFormat
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import kotlinx.coroutines.launch

/**
 * Shows the tap-to-talk [JarvisOrbView] on every launcher surface. `addContentView` is the wrong seam: the orb is
 * added right after onCreate, but Home and the screensaver add their own content (Compose root, photo-frame surface,
 * chrome) to the same frame *later*, so those siblings draw over the orb and steal its touches.
 *
 * Instead the orb is its own guaranteed-on-top sub-window ([WindowManager.LayoutParams.TYPE_APPLICATION_PANEL],
 * tied to the Activity's decor token — no overlay permission). It sits above whatever the Activity draws, regardless
 * of order. Added on resume and removed on pause, tracked per Activity, so it is added once and always removed — no
 * window leak. [WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE] keeps it out of the focus/IME path; it stays touchable
 * so the tap lands.
 *
 * It rides on Home and the screensaver ([PhotoFramePreviewActivity]) — exactly where
 * [com.immortal.launcher.jarvis.wake.HearthpaneWake] listens — so the orb extends that mechanism, breathing a ring
 * while the wake word is being heard. Over the screensaver it is dimmed, staying visible and tappable without first
 * waking the frame.
 */
internal object JarvisOrbHost : Application.ActivityLifecycleCallbacks {
  private const val TAG = "JarvisOrbHost"

  /** The orb currently shown for each resumed launcher Activity, so add/remove stays balanced. */
  private val shown = mutableMapOf<Activity, JarvisOrbView>()

  fun install(application: Application) = application.registerActivityLifecycleCallbacks(this)

  override fun onActivityResumed(activity: Activity) {
    if (activity !is ComponentActivity || !wantsOrb(activity) || shown.containsKey(activity)) return
    val dimmed = activity is PhotoFramePreviewActivity
    runCatching {
      val view = JarvisOrbView(activity, dimmed)
      activity.windowManager.addView(view, layoutParams(activity))
      shown[activity] = view
      Log.i(JarvisOrbView.TAG, "orb attached to ${activity.javaClass.simpleName} (dimmed=$dimmed)")
      activity.lifecycleScope.launch {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
          HearthpaneWake.listening.collect { view.setListening(it) }
        }
      }
    }.onFailure { Log.w(TAG, "could not attach the Jarvis orb to ${activity.javaClass.simpleName}", it) }
  }

  override fun onActivityPaused(activity: Activity) = remove(activity)

  override fun onActivityDestroyed(activity: Activity) = remove(activity)

  /** Idempotent: removes the orb window if one is up for [activity]. */
  private fun remove(activity: Activity) {
    val view = shown.remove(activity) ?: return
    runCatching { activity.windowManager.removeView(view) }
        .onFailure { Log.w(TAG, "could not remove the Jarvis orb from ${activity.javaClass.simpleName}", it) }
  }

  /** A sub-window of the Activity, pinned in the true bottom-end corner — below Home's status glyph. */
  private fun layoutParams(activity: Activity): WindowManager.LayoutParams {
    val density = activity.resources.displayMetrics.density
    val box = (JarvisOrbView.BOX_DP * density).toInt()
    val inset = (JarvisOrbView.INSET_DP * density).toInt()
    return WindowManager.LayoutParams(
        box, box,
        WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
      token = activity.window.decorView.windowToken
      gravity = Gravity.BOTTOM or Gravity.END
      x = inset
      y = inset
    }
  }

  /** The launcher's own surfaces: Home and the screensaver. Settings and transient dialogs do not carry the orb. */
  private fun wantsOrb(activity: Activity): Boolean =
      activity is HomeActivity || activity is PhotoFramePreviewActivity

  override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
  override fun onActivityStarted(activity: Activity) = Unit
  override fun onActivityStopped(activity: Activity) = Unit
  override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
