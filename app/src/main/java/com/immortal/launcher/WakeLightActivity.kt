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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextAlign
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

  /** Home, an alarm or anything else over a preview ends it; turning the Portal doesn't. */
  override fun onStop() {
    super.onStop()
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

/** The shortest wait between two looks at the ramp; the one-minute preview needs it to stay smooth. */
private const val RAMP_STEP_MS = 100L
/** Looks at a long ramp: some eight per brightness step, and four per level of the fastest colour channel. */
private const val LOOKS_PER_RAMP = 2_000L
private const val HOLD_CHECK_MS = 5_000L

private const val FIRST_LEVEL = 0.05f
/** Android hands the panel a whole number up to this, cutting off the rest. */
private const val PANEL_STEPS = 255f

private val EMBER = Color(0xFF2A0E00)
private val AMBER = Color(0xFFFF8A3D)
private val DAY = Color(0xFFFFF4E0)

/** Ember -> amber -> warm daylight. */
internal fun wakeLightColour(progress: Float): Color =
    if (progress < 0.5f) lerp(EMBER, AMBER, progress * 2f) else lerp(AMBER, DAY, (progress - 0.5f) * 2f)

/** The line at the bottom of the light: [ink] on a [pill] that lets some of the page through. */
internal enum class WakeLineLook(val ink: Color, val pill: Color) {
  /** While the page is dark: a dim warm line, so the text is not the brightest thing in the bedroom. */
  DIM(ink = Color(0xA6FFD9B8), pill = Color(0x99000000)),
  /** Once the page itself gives light. */
  LIT(ink = EMBER, pill = Color(0x66FFFFFF)),
}

/** How light the page is when the line turns from [WakeLineLook.DIM] to [WakeLineLook.LIT]; both read well there. */
private const val LIT_PAGE_LUMINANCE = 0.18f

/** The page only ever gets lighter, so the line changes once in a sunrise. */
internal fun wakeLineLook(page: Color): WakeLineLook =
    if (page.luminance() < LIT_PAGE_LUMINANCE) WakeLineLook.DIM else WakeLineLook.LIT

/**
 * How long to leave [light] alone after a look at [now]: never long enough to skip a step of brightness or colour.
 * The looks before the chime and before full brightness stay close together, so neither comes later.
 */
private fun wakeLightWaitMs(light: WakeLightState.Light, now: Long): Long {
  val progress = WakeLightState.progress(light, now)
  if (progress >= 1f) return HOLD_CHECK_MS
  val wait = (light.rampMinutes * 60_000L / LOOKS_PER_RAMP).coerceAtLeast(RAMP_STEP_MS)
  val next = WakeLightState.progress(light, now + wait)
  val chimeNext = WakeLightState.chimeDue(light, next) && !WakeLightState.chimeDue(light, progress)
  return if (chimeNext || next >= 1f) RAMP_STEP_MS else wait
}

/**
 * Runs [light] until it is no longer [stillOn]. [onBrightness] is called at once, then only when the panel would show
 * another step: each call lays the window out again. [onColour] is called at every look, often with the same colour.
 */
internal suspend fun driveWakeLight(light: WakeLightState.Light, stillOn: () -> Boolean, onColour: (Color) -> Unit,
    onBrightness: (Float) -> Unit, takeChime: (Float) -> Boolean, playChime: () -> Unit,
    now: () -> Long = { MonotonicMs.now() }, wait: suspend (Long) -> Unit = { delay(it) }) {
  var shownStep: Int? = null
  while (stillOn()) {
    val at = now()
    val progress = WakeLightState.progress(light, at)
    onColour(wakeLightColour(progress))
    // Drive the hardware backlight up alongside the on-screen colour.
    val level = FIRST_LEVEL + progress * (1f - FIRST_LEVEL)
    val step = (level * PANEL_STEPS).toInt()
    if (step != shownStep) {
      shownStep = step
      onBrightness(level)
    }
    if (takeChime(progress)) playChime()
    wait(wakeLightWaitMs(light, at))
  }
}

@Composable
private fun WakeLightScreen(light: WakeLightState.Light, stillOn: () -> Boolean, takeChime: (Float) -> Boolean,
    onBrightness: (Float) -> Unit, onDismiss: () -> Unit, onRunOut: () -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  // Compared with the one shown: the same colour again draws nothing.
  var colour by remember { mutableStateOf(wakeLightColour(WakeLightState.progress(light))) }
  androidx.activity.compose.BackHandler(onBack = onDismiss)

  LaunchedEffect(light) {
    driveWakeLight(light, stillOn, onColour = { colour = it }, onBrightness = onBrightness, takeChime = takeChime,
        playChime = {
          runCatching { ChimePlayer.playWakeLightChime(context) }
              .onFailure { Log.w("ImmortalSunrise", "wake light chime failed", it) }
        })
    onRunOut()
  }

  Box(
      modifier = Modifier.fillMaxSize().background(colour).dismissScrim("Dismiss") { onDismiss() },
      contentAlignment = Alignment.BottomCenter,
  ) {
    WakeLine(wakeLineLook(colour))
  }
}

/** Its own composable: the page's many colours leave it alone until the look changes. */
@Composable
private fun WakeLine(look: WakeLineLook) {
  Surface(color = look.pill, shape = RoundedCornerShape(24.dp), modifier = Modifier.padding(28.dp)) {
    Text("☀ Good morning — tap to dismiss",
        color = look.ink, fontSize = 30.sp, lineHeight = 38.sp, textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp))
  }
}
