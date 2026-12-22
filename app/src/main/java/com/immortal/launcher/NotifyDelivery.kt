/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject

/** What a notification really did, for the caller that asked over HTTP. */
internal data class NotifyResult(
    val shown: Boolean = false,
    /** A smoke, leak, gas or CO alert has the screen: the message shows once that is over. */
    val waiting: Boolean = false,
    /** Why a requested message is not on screen; null when it is, or none was asked for. */
    val shownProblem: String? = null,
    val image: String = NOT_REQUESTED,
    val sound: String = NOT_REQUESTED,
    val speak: SpeakResult? = null,
    val speakTruncated: Boolean = false,
    val stopped: Boolean = false,
) {
  /** At least one requested thing was done or accepted. */
  val delivered: Boolean get() = shown || waiting || sound == ACCEPTED || speak == SpeakResult.QUEUED ||
      speak == SpeakResult.UNCONFIRMED || stopped

  fun json(): JSONObject = JSONObject().put("ok", delivered).apply {
    if (!delivered) put("error", "nothing_delivered")
    put("shown", shown)
    if (waiting) put("waiting", true)
    shownProblem?.let { put("shownProblem", it) }
    put("image", image)
    put("sound", sound)
    put("speak", speak?.code ?: NOT_REQUESTED)
    speak?.let { put("speakMessage", it.message) }
    if (speakTruncated) put("speakTruncated", true)
    if (stopped) put("stopped", true)
  }

  companion object {
    const val NOT_REQUESTED = "not_requested"
    const val ACCEPTED = "accepted"
    const val REFUSED = "refused_source"
    const val DO_NOT_DISTURB = "do_not_disturb"
    const val QUIET_HOURS = "quiet_hours"
    const val NOT_SHOWN = "not_shown"
    const val CRITICAL_ALERT = "critical_alert_on_screen"
  }
}

/**
 * Turns one [NotifyPayload] into a message, a sound and a spoken line: the same for MQTT and for the
 * fleet agent's `POST /notify`, so the two can't drift. Pure; Android is behind [Port].
 */
internal class NotifyDelivery(private val port: Port) {
  interface Port {
    fun overlayReady(): Boolean
    /** A critical takeover has the screen, so [show] keeps the message for later. */
    fun criticalUp(): Boolean
    fun wakeScreen()
    /** [onTap] runs when the message is tapped; null leaves a tap as a plain dismiss. */
    fun show(spec: NotifyPayload, onTap: (() -> Unit)?)
    fun openTarget(target: String)
    fun doNotDisturb(): Boolean
    fun quietHours(): Boolean
    /** Whether the source is allowed; whether it loads is only known later, and shown on the card. */
    fun imageAllowed(source: String): Boolean
    /** False when the source is not allowed. */
    fun playSound(source: String, volume: Float): Boolean
    fun stopAudio()
    fun stopSpeech()
  }

  /**
   * [speak] is how the caller wants to ask: waiting for the answer (HTTP) or not (MQTT, which has none).
   * [quietSounds] silences `sound` during quiet hours: on for HTTP, off for MQTT, where households may
   * rely on it for a doorbell. Speech is always silent then.
   */
  fun deliver(spec: NotifyPayload, quietSounds: Boolean, speak: (text: String, volume: Float, delayMs: Long) -> SpeakResult?): NotifyResult {
    if (spec.stop) port.stopAudio()
    val text = spec.speak?.let(SpeechText::of)
    val waiting = spec.hasVisual && port.criticalUp()
    val ready = spec.hasVisual && !waiting && port.overlayReady()
    if (spec.hasVisual) {
      if (spec.wakeScreen) port.wakeScreen()
      port.show(spec, onTap(spec, spoken = text != null))
    }
    val sound = when {
      spec.sound.isNullOrBlank() -> NotifyResult.NOT_REQUESTED
      port.doNotDisturb() -> NotifyResult.DO_NOT_DISTURB
      quietSounds && port.quietHours() -> NotifyResult.QUIET_HOURS
      port.playSound(spec.sound, spec.volume) -> NotifyResult.ACCEPTED
      else -> NotifyResult.REFUSED
    }
    return NotifyResult(
        shown = ready,
        waiting = waiting,
        shownProblem = when {
          waiting -> NotifyResult.CRITICAL_ALERT
          spec.hasVisual && !ready -> "screen_service_not_ready"
          else -> null
        },
        image = when {
          spec.image == null -> NotifyResult.NOT_REQUESTED
          !ready && !waiting -> NotifyResult.NOT_SHOWN
          port.imageAllowed(spec.image) -> NotifyResult.ACCEPTED
          else -> NotifyResult.REFUSED
        },
        sound = sound,
        speak = text?.let { speak(it.text, spec.volume, if (sound == NotifyResult.ACCEPTED) CHIME_FIRST_MS else 0L) },
        speakTruncated = text?.truncated == true,
        stopped = spec.stop)
  }

  private companion object {
    /** Let a chime be heard before the words, as a call to dinner does. */
    const val CHIME_FIRST_MS = 1_300L
  }

  /** Tapping a message that is also being read out silences it, whatever else the tap does. */
  private fun onTap(spec: NotifyPayload, spoken: Boolean): (() -> Unit)? {
    val target = spec.onTap
    if (target == null && !spoken) return null
    return {
      if (spoken) port.stopSpeech()
      target?.let(port::openTarget)
    }
  }
}
