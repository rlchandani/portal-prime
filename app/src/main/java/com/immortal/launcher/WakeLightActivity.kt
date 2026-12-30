/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Intent
import android.content.Context
import android.os.Bundle
import android.util.Log
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The sunrise wake light: the screen brightens gradually from a deep ember through warm
 * amber to bright daylight over the chosen ramp, optionally finishing with a soft chime
 * crescendo. People pay real money for a wake light; here the always-on panel is one.
 *
 * Launched by [SunriseReceiver] at the alarm time. Tap anywhere to dismiss; it ends by itself
 * [WakeLightState.HOLD_MINUTES] after full brightness.
 *
 * The settings page opens it as a [SunrisePreview] instead, which only ever closes itself. The launch mode stays
 * standard: the real light's CLEAR_TOP then replaces an open preview with a new instance, never through onNewIntent.
 */
class WakeLightActivity : ComponentActivity() {
  companion object {
    const val EXTRA_RAMP_MIN = "ramp_min"
    const val EXTRA_CHIME = "chime"
    const val EXTRA_PREVIEW = "preview"
    private const val STATE_PREVIEW_SINCE = "preview_since"
    private const val STATE_PREVIEW_CHIMED = "preview_chimed"

    internal fun intent(context: Context, light: WakeLightState.Light): Intent = Intent(context, WakeLightActivity::class.java)
        .putExtra(EXTRA_RAMP_MIN, light.rampMinutes)
        .putExtra(EXTRA_CHIME, light.chime)

    internal fun previewIntent(context: Context, chime: Boolean): Intent = Intent(context, WakeLightActivity::class.java)
        .putExtra(EXTRA_PREVIEW, true)
        .putExtra(EXTRA_CHIME, chime)
  }

  /** Set only while this screen is a preview from Settings. */
  private var preview: SunrisePreview? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Show over the lock screen and wake the device.
    window.addFlags(
        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)

    if (intent.getBooleanExtra(EXTRA_PREVIEW, false)) {
      openPreview(savedInstanceState)
      return
    }
    // The light under way, not the launch extras: turning the Portal rebuilds this screen mid-ramp.
    val light = WakeLightState.current()
        ?: WakeLightState.started(intent.getIntExtra(EXTRA_RAMP_MIN, 20), intent.getBooleanExtra(EXTRA_CHIME, true))
    setContent {
      ProvideHearthpaneTouchTargets {
        WakeLightScreen(light, stillOn = { WakeLightState.active(light, MonotonicMs.now()) != null },
            takeChime = { WakeLightState.takeChime(light, it) }, onBrightness = ::applyBrightness,
            onDismiss = ::dismiss, onRunOut = ::runOut)
      }
    }
  }

  private fun openPreview(saved: Bundle?) {
    if (ScreenOwner.waking() != null) { // the real thing is on: show that, and leave it alone
      finish()
      ScreenOwner.reclaim(this)
      return
    }
    val chime = intent.getBooleanExtra(EXTRA_CHIME, true)
    // Turning the Portal rebuilds this screen; the ramp carries on.
    val shown = if (saved != null && saved.containsKey(STATE_PREVIEW_SINCE)) {
      SunrisePreview(WakeLightState.Light(SunrisePreview.RAMP_MINUTES, chime, saved.getLong(STATE_PREVIEW_SINCE)),
          chimed = saved.getBoolean(STATE_PREVIEW_CHIMED))
    } else SunrisePreview.started(chime)
    preview = shown
    setContent {
      ProvideHearthpaneTouchTargets {
        WakeLightScreen(shown.light, stillOn = { shown.on(waking = ScreenOwner.waking() != null) },
            takeChime = shown::takeChime, onBrightness = ::applyBrightness,
            onDismiss = { finish() }, onRunOut = { finish() })
      }
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    preview?.let {
      outState.putLong(STATE_PREVIEW_SINCE, it.light.sinceMs)
      outState.putBoolean(STATE_PREVIEW_CHIMED, it.chimed)
    }
  }

  private val real get() = !intent.getBooleanExtra(EXTRA_PREVIEW, false)

  override fun onStart() {
    super.onStart()
    if (real) CallUnderWaking.pageStarted()
  }

  /** Home, an alarm or anything else over a preview ends it; turning the Portal doesn't. */
  override fun onStop() {
    super.onStop()
    if (real) CallUnderWaking.pageStopped(isFinishing, isChangingConfigurations)
    if (preview != null && !isChangingConfigurations) finish()
  }

  private fun dismiss() {
    if (isFinishing) return
    end(attended = true)
    BriefingLauncher.afterWake(this)
    finish()
  }

  /** Full brightness for [WakeLightState.HOLD_MINUTES] and nobody came: give the screen back and say so. */
  private fun runOut() {
    if (isFinishing) return
    if (!WakeLightState.attended) {
      val since = System.currentTimeMillis() - WakeLightState.sinceStartMs()
      val missed = AlarmLedger.Missed(WakeLightState.LEDGER_ID, WakeLightState.LABEL, since)
      MissedAlarms.notify(this, AlarmLedgerStore.edit(this) { it.withMissed(missed) })
    }
    end(attended = false)
    finish()
  }

  private fun end(attended: Boolean) {
    WakeLightState.ended()
    SunriseReceiver.clearNotification(this)
    ScreenOwner.ownerEnded(this, attended)
  }

  private fun applyBrightness(level: Float) {
    window.attributes = window.attributes.apply { screenBrightness = level.coerceIn(0.02f, 1f) }
  }
}

/** Smooth to the eye over a ramp of minutes, without drawing at 60 frames a second for all of it. */
private const val RAMP_STEP_MS = 100L
private const val HOLD_CHECK_MS = 5_000L

@Composable
private fun WakeLightScreen(light: WakeLightState.Light, stillOn: () -> Boolean, takeChime: (Float) -> Boolean,
    onBrightness: (Float) -> Unit, onDismiss: () -> Unit, onRunOut: () -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  var progress by remember { mutableFloatStateOf(WakeLightState.progress(light)) }
  androidx.activity.compose.BackHandler(onBack = onDismiss)

  LaunchedEffect(light) {
    while (stillOn()) {
      progress = WakeLightState.progress(light)
      // Drive the hardware backlight up alongside the on-screen colour.
      onBrightness(0.05f + progress * 0.95f)
      if (takeChime(progress)) runCatching { ChimePlayer.playWakeLightChime(context) }
          .onFailure { Log.w("ImmortalSunrise", "wake light chime failed", it) }
      delay(if (progress < 1f) RAMP_STEP_MS else HOLD_CHECK_MS)
    }
    onRunOut()
  }

  // Ember -> amber -> warm daylight.
  val ember = Color(0xFF2A0E00)
  val amber = Color(0xFFFF8A3D)
  val day = Color(0xFFFFF4E0)
  val color = if (progress < 0.5f) lerp(ember, amber, progress * 2f) else lerp(amber, day, (progress - 0.5f) * 2f)

  Box(
      modifier = Modifier.fillMaxSize().background(color).dismissScrim("Dismiss") { onDismiss() },
      contentAlignment = Alignment.BottomCenter,
  ) {
    Surface(color = Color(0x33000000), shape = RoundedCornerShape(16.dp),
        modifier = Modifier.padding(28.dp)) {
      Text("☀ Good morning — tap to dismiss",
          color = Color(0xCCFFFFFF), fontSize = 16.sp,
          modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
    }
  }
}
