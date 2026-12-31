/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.jarvis.HearthpaneScreens
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets
import com.immortal.launcher.jarvis.ScreenContext
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.content.IntentFilter
import android.os.Bundle
import android.os.PowerManager
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import com.immortal.launcher.jarvis.HearthpaneTools
import com.immortal.launcher.jarvis.JarvisHighlight
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Home Control Center (the approved big-ideas mock): the live floor plan and everything around it.
 * Live state only while this is on screen ([ControlCenter.setVisible]); animations run only while
 * resumed with the screen on and stop the moment it dims ([motion]).
 */
class ControlCenterActivity : ComponentActivity() {
  /** True while animations may run: resumed, screen interactive, no dream on top. */
  private val motion = mutableStateOf(false)
  private val screen = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { updateMotion() }
  }
  private var resumed = false
  private var started = false
  /** Jarvis is pointing at something here (a highlight or a home_control room), so the plan animates under its card. */
  private var pointing = false
  /** Screen asked for by the latest intent (fleet `open_control_center`, banners). */
  private val requested = mutableStateOf<Pair<CcScreen, Long>?>(null)
  /** Builds the first frame over a few unseen frames (see [CcFirstDraw]). */
  private val firstDraw = CcFirstDraw()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val start = screenOf(intent)
    setContent {
      ProvideHearthpaneTouchTargets {
        CcApp(motion = motion.value, initialScreen = start ?: CcScreen.MAP, requested = requested.value, onExit = ::finish,
            firstDraw = firstDraw)
      }
    }
    firstDraw.hold(window.decorView)
    // The Compose root paints the whole window opaque, so the theme's window background would only
    // be a second full-screen fill on every frame.
    window.setBackgroundDrawable(null)
    // Floating Jarvis: Control Center is what `screen_context` describes while it's on screen.
    HearthpaneScreens.track(this, HearthpaneScreens.Entry({ HearthpaneScreens.CONTROL_CENTER }) {
      ScreenContext.controlCenter(ControlCenter.state(this).value)
    })
    lifecycleScope.launch {
      combine(CcJarvisHome.flash, JarvisHighlight.current) { f, h ->
        f != null || h?.target?.let { HearthpaneTools.screenOf(it) == HearthpaneScreens.CONTROL_CENTER } == true
      }.distinctUntilChanged().collect { pointing = it; updateMotion() }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    screenOf(intent)?.let { requested.value = it to System.nanoTime() }
  }

  private fun screenOf(intent: Intent?): CcScreen? =
      intent?.getStringExtra(EXTRA_SCREEN)?.let { n -> CcScreen.entries.firstOrNull { it.name.equals(n, ignoreCase = true) } }

  override fun onStart() {
    super.onStart()
    started = true
    CcJarvisHome.screenStarted()
    CcGpuTrim.instance.started()
    // Visible first: the settings reload then publishes once, with the plan models built on the
    // engine thread before the first frame instead of inside it (a hidden engine keeps none).
    ControlCenter.setVisible(this, true)
    ControlCenter.reloadSettings(this)
    registerReceiver(screen, IntentFilter().apply {
      addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
      addAction(Intent.ACTION_DREAMING_STARTED); addAction(Intent.ACTION_DREAMING_STOPPED)
    })
  }

  override fun onResume() { super.onResume(); resumed = true; updateMotion() }

  override fun onPause() { resumed = false; updateMotion(); super.onPause() }

  override fun onStop() {
    started = false
    CcJarvisHome.screenStopped()
    updateMotion()
    runCatching { unregisterReceiver(screen) }
    ControlCenter.setVisible(this, false)
    ControlCenterBanners.releaseActivity(this)
    CcGpuTrim.instance.stopped()
    super.onStop()
  }

  /** Focus means no dream window is on top, so a dream left over from before CC opened is over. */
  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) { PresenceHub.onAppFocused(this); updateMotion() }
  }

  // Not onUserInteraction: Android calls that too when another screen opens over this one, without a touch.
  override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
    if (ev.actionMasked == MotionEvent.ACTION_DOWN) PresenceHub.onTouched(this)
    return super.dispatchTouchEvent(ev)
  }

  private fun updateMotion() {
    val interactive = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false
    motion.value = ccMotionAllowed(resumed, interactive, PresenceHub.current.screen, pointedAt = started && pointing)
  }

  companion object {
    /** Optional [CcScreen] name to open on (fleet `open_control_center`, banners). */
    const val EXTRA_SCREEN = "screen"

    fun intent(context: Context): Intent = Intent(context, ControlCenterActivity::class.java)

    internal fun open(context: Context, screen: CcScreen? = null) {
      runCatching {
        context.startActivity(intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { screen?.let { putExtra(EXTRA_SCREEN, it.name) } })
      }.onFailure { Log.w("ImmortalCc", "Control Center could not open", it) }
    }
  }
}

/**
 * Animations run only while resumed, with the screen on and no dream on top — or while Jarvis's
 * floating card (which pauses this screen but leaves it in view) points at something here
 * ([pointedAt]: started and pointing), so the room it changed visibly pulses under the card.
 */
internal fun ccMotionAllowed(resumed: Boolean, interactive: Boolean, screen: ScreenState, pointedAt: Boolean = false): Boolean =
    (resumed || pointedAt) && interactive && screen != ScreenState.DREAMING
