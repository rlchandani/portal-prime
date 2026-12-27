/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.media.AudioManager
import android.os.PowerManager
import android.provider.Settings
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import com.immortal.launcher.jarvis.wake.WakeAudioFacts
import java.time.ZoneId

/** Is the screen bright enough that everyone in the room sees the countdown? Pure. */
internal object RoomLookBrightness {
  /** Percent of full brightness. Below it a picture is refused; the screen is never made brighter for one. */
  const val BRIGHT_PERCENT = 20

  /** [window] is the window's own brightness from 0 to 1, or below 0 to follow the [system] percent. */
  fun bright(window: Float, system: Int?): Boolean? = when {
    window >= 0f -> window * 100f >= BRIGHT_PERCENT
    system == null -> null
    else -> system >= BRIGHT_PERCENT
  }
}

/**
 * Is anyone but the wake word using the microphone? Android tells how many recordings run, not whose. The wake word
 * says at once that it stopped, while its recording goes on for a moment, so one more is allowed for [GRACE_MS].
 */
internal class RoomLookMicWatch {
  private var wakeMs: Long? = null

  @Synchronized
  fun busy(recordings: Int, wakeListening: Boolean, nowMs: Long): Boolean {
    if (wakeListening) wakeMs = nowMs
    val own = wakeMs?.let { nowMs - it <= GRACE_MS } == true
    return recordings > if (own) 1 else 0
  }

  companion object { const val GRACE_MS = 2_000L }
}

/**
 * Reads [RoomLookFacts] from the running app, on any thread. Each fact on its own: what throws or isn't loaded yet is
 * null, and null refuses. [inFront] and [windowBrightness] come from the asking screen, which must keep them safe to
 * read from here.
 */
internal class RoomLookFactsReader(context: Context, private val inFront: () -> Boolean, private val windowBrightness: () -> Float) {
  private val app = context.applicationContext
  private val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
  private val power = app.getSystemService(Context.POWER_SERVICE) as? PowerManager

  fun read(nowMs: Long = MonotonicMs.now()): RoomLookFacts = RoomLookFacts(
      cameraGranted = known { WhosThereCamera.granted(app) },
      inFront = known(inFront),
      screenAwake = known { power?.let { it.isInteractive && !HearthpaneWake.dreaming() } },
      screenBright = known { RoomLookBrightness.bright(windowBrightness(), systemPercent()) },
      inCall = known { call() },
      jarvisTalking = known { HearthpaneWake.engaged.value || otherRecording(nowMs) ?: return@known null },
      alarm = known { ScreenOwner.interrupting() != null },
      kidsMode = known { ControlCenterConfig.load(app).kids },
      guestMode = known { GuestMode.isOn() },
      recognitionPaused = known { if (WhosThereStore.loaded.value) paused() else null },
      quiet = known { quiet(app) },
      haMark = known { RoomLookPairing.mark(HaConfig.baseUrl(app), HaConfig.token(app)) },
      zone = ZoneId.systemDefault())

  private fun <T> known(read: () -> T?): T? = runCatching(read).getOrNull()

  private fun systemPercent(): Int? = known {
    DisplayControl.brightnessPercentOf(Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS))
  }

  private fun call(): Boolean? {
    if (Calling.state.value.busy || DreamPolicy.inStockHandoff) return true
    // Not WakeAudioFacts.read: that answers "free" when it can't tell.
    val manager = audio ?: return null
    return WakeAudioFacts.isCallMode(manager.mode) ||
        WakeAudioFacts.hasCallCapture(manager.activeRecordingConfigurations.map { it.clientAudioSource })
  }

  private fun otherRecording(nowMs: Long): Boolean? =
      audio?.let { mic.busy(it.activeRecordingConfigurations.size, HearthpaneWake.listening.value, nowMs) }

  private fun paused(): Boolean = WhosThereStore.settingsState.value.pausedUntilMs > System.currentTimeMillis()

  companion object {
    /** One for the app: Settings and the picture screen follow the same wake word. */
    private val mic = RoomLookMicWatch()

    fun quiet(context: Context): RoomLookQuiet =
        ChimeConfig.load(context).let { RoomLookQuiet(it.quietHoursOn, it.quietStartMin, it.quietEndMin) }
  }
}
