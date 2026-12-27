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

  companion object {
    const val GRACE_MS = 2_000L
    /** One for the app: Settings and the picture screen follow the same wake word. */
    val shared = RoomLookMicWatch()
  }
}

/** The running app, as [RoomLookFactsReader] asks it. Null, or throwing, means "can't tell". */
internal interface RoomLookSource {
  fun cameraGranted(): Boolean?
  fun interactive(): Boolean?
  fun dreaming(): Boolean?
  fun brightnessPercent(): Int?
  /** A call of Hearthpane's, or one handed to the Portal's own app. */
  fun callBusy(): Boolean?
  fun audioMode(): Int?
  /** The audio source of every recording under way, the wake word's included. */
  fun recordings(): List<Int>?
  fun wakeEngaged(): Boolean?
  fun wakeListening(): Boolean?
  fun interrupted(): Boolean?
  fun kids(): Boolean?
  fun guest(): Boolean?
  /** Null until the settings are loaded. */
  fun pausedUntilMs(): Long?
  fun quiet(): RoomLookQuiet?
  fun haMark(): String?
}

/**
 * Turns [source] into [RoomLookFacts], on any thread. Each fact on its own: what throws or isn't known is null, and null
 * refuses. [inFront] and [windowBrightness] come from the asking screen, which must keep them safe to read from here.
 */
internal class RoomLookFactsReader(private val source: RoomLookSource, private val inFront: () -> Boolean,
                                   private val windowBrightness: () -> Float, private val mic: RoomLookMicWatch = RoomLookMicWatch.shared) {
  fun read(nowMs: Long = MonotonicMs.now(), wallMs: Long = System.currentTimeMillis()): RoomLookFacts = RoomLookFacts(
      cameraGranted = known { source.cameraGranted() },
      inFront = known(inFront),
      screenAwake = known { awake() },
      screenBright = known { RoomLookBrightness.bright(windowBrightness(), known { source.brightnessPercent() }) },
      inCall = known { call() },
      jarvisTalking = known { talking(nowMs) },
      alarm = known { source.interrupted() },
      kidsMode = known { source.kids() },
      guestMode = known { source.guest() },
      recognitionPaused = known { source.pausedUntilMs()?.let { it > wallMs } },
      quiet = known { source.quiet() },
      haMark = known { source.haMark() },
      zone = ZoneId.systemDefault())

  private fun <T> known(read: () -> T?): T? = runCatching(read).getOrNull()

  private fun awake(): Boolean? {
    val on = source.interactive() ?: return null
    val dreaming = source.dreaming() ?: return null
    return on && !dreaming
  }

  private fun call(): Boolean? {
    if (source.callBusy() ?: return null) return true
    if (WakeAudioFacts.isCallMode(source.audioMode() ?: return null)) return true
    return WakeAudioFacts.hasCallCapture(source.recordings() ?: return null)
  }

  private fun talking(nowMs: Long): Boolean? {
    if (source.wakeEngaged() ?: return null) return true
    val recordings = source.recordings() ?: return null
    return mic.busy(recordings.size, source.wakeListening() ?: return null, nowMs)
  }
}

/** The app and its Portal. */
internal class RoomLookAndroidSource(context: Context) : RoomLookSource {
  private val app = context.applicationContext
  private val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
  private val power = app.getSystemService(Context.POWER_SERVICE) as? PowerManager

  override fun cameraGranted(): Boolean = WhosThereCamera.granted(app)
  override fun interactive(): Boolean? = power?.isInteractive
  override fun dreaming(): Boolean = HearthpaneWake.dreaming()
  override fun brightnessPercent(): Int =
      DisplayControl.brightnessPercentOf(Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS))
  override fun callBusy(): Boolean = Calling.state.value.busy || DreamPolicy.inStockHandoff
  // Not WakeAudioFacts.read: that answers "free" when it can't tell.
  override fun audioMode(): Int? = audio?.mode
  override fun recordings(): List<Int>? = audio?.activeRecordingConfigurations?.map { it.clientAudioSource }
  override fun wakeEngaged(): Boolean = HearthpaneWake.engaged.value
  override fun wakeListening(): Boolean = HearthpaneWake.listening.value
  override fun interrupted(): Boolean = ScreenOwner.interrupting() != null
  override fun kids(): Boolean = ControlCenterConfig.load(app).kids
  override fun guest(): Boolean = GuestMode.isOn()
  override fun pausedUntilMs(): Long? =
      if (WhosThereStore.loaded.value) WhosThereStore.settingsState.value.pausedUntilMs else null
  override fun quiet(): RoomLookQuiet = quiet(app)
  override fun haMark(): String? = RoomLookPairing.mark(HaConfig.baseUrl(app), HaConfig.token(app))

  companion object {
    fun quiet(context: Context): RoomLookQuiet =
        ChimeConfig.load(context).let { RoomLookQuiet(it.quietHoursOn, it.quietStartMin, it.quietEndMin) }
  }
}
