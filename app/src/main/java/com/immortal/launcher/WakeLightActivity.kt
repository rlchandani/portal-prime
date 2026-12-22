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
 */
class WakeLightActivity : ComponentActivity() {
  companion object {
    const val EXTRA_RAMP_MIN = "ramp_min"
    const val EXTRA_CHIME = "chime"

    internal fun intent(context: Context, light: WakeLightState.Light): Intent = Intent(context, WakeLightActivity::class.java)
        .putExtra(EXTRA_RAMP_MIN, light.rampMinutes)
        .putExtra(EXTRA_CHIME, light.chime)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Show over the lock screen and wake the device.
    window.addFlags(
        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)

    // The light under way, not the launch extras: turning the Portal rebuilds this screen mid-ramp.
    val light = WakeLightState.current()
        ?: WakeLightState.started(intent.getIntExtra(EXTRA_RAMP_MIN, 20), intent.getBooleanExtra(EXTRA_CHIME, true))
    setContent { ProvideHearthpaneTouchTargets { WakeLightScreen(light, ::applyBrightness, ::dismiss, ::runOut) } }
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
      val missed = AlarmLedger.Missed(WakeLightState.MISSED_ID, "Sunrise alarm", since)
      AlarmLedgerStore.edit(this) { it.withMissed(missed) }
      MissedAlarms.notify(this, missed)
    }
    end(attended = false)
    finish()
  }

  private fun end(attended: Boolean) {
    WakeLightState.ended()
    SunriseReceiver.clearNotification(this)
    SleepScheduler.onWakingEnded(this, attended)
  }

  private fun applyBrightness(level: Float) {
    window.attributes = window.attributes.apply { screenBrightness = level.coerceIn(0.02f, 1f) }
  }
}

/** Smooth to the eye over a ramp of minutes, without drawing at 60 frames a second for all of it. */
private const val RAMP_STEP_MS = 100L
private const val HOLD_CHECK_MS = 5_000L

@Composable
private fun WakeLightScreen(light: WakeLightState.Light, onBrightness: (Float) -> Unit, onDismiss: () -> Unit,
    onRunOut: () -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  var progress by remember { mutableFloatStateOf(WakeLightState.progress(light)) }
  androidx.activity.compose.BackHandler(onBack = onDismiss)

  LaunchedEffect(light) {
    while (WakeLightState.active(light, MonotonicMs.now()) != null) {
      progress = WakeLightState.progress(light)
      // Drive the hardware backlight up alongside the on-screen colour.
      onBrightness(0.05f + progress * 0.95f)
      if (WakeLightState.takeChime(light, progress)) runCatching { ChimePlayer.playWakeLightChime(context) }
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
