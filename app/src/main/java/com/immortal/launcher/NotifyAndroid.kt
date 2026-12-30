/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import java.util.TimeZone
import org.json.JSONObject

/** [NotifyDelivery] on a real Portal, for both producers: MQTT and the fleet agent. */
internal class NotifyAndroid(context: Context) : NotifyDelivery.Port, FleetNotify {
  private val app = context.applicationContext ?: context
  private val delivery = NotifyDelivery(this)

  /** MQTT: nobody waits for an answer. Any thread. */
  fun deliver(spec: NotifyPayload) {
    delivery.deliver(spec, quietSounds = false) { text, volume, delayMs ->
      SpokenAnnouncements.of(app).post(text, volume, delayMs)
      null
    }
  }

  // --- FleetNotify, on the HTTP worker ----------------------------------------

  override fun notify(spec: NotifyPayload): NotifyResult =
      delivery.deliver(spec, quietSounds = true) { text, volume, delayMs -> SpokenAnnouncements.of(app).ask(text, volume, delayMs) }

  override fun notifyStatus(): JSONObject {
    val s = SpokenAnnouncements.of(app).status() ?: return FleetReply.err("busy")
    return FleetReply.ok().put("screenReady", overlayReady()).put("speech", JSONObject()
        .put("enabled", s.enabled)
        .put("state", s.voice.state.code)
        .put("message", s.voice.summary)
        .put("engine", s.voice.engine ?: JSONObject.NULL)
        .put("offlineVoices", s.voice.offlineVoices)
        .put("language", s.voice.language)
        .put("speaking", s.speaking)
        .put("waiting", s.waiting)
        .put("last", s.lastEnd ?: JSONObject.NULL))
  }

  // --- NotifyDelivery.Port -----------------------------------------------------

  override fun overlayReady(): Boolean = NotificationOverlay.ready

  override fun criticalUp(): Boolean = CriticalTakeover.up

  /**
   * Always called when requested: idempotent if the device is already interactive, and it dismisses
   * the photo dream if that is in front (PowerManager reports isInteractive=true while dreaming, so a
   * screen-on check alone misses it, and PresenceHub only knows this process's dream).
   */
  override fun wakeScreen() { ScreenControl.wake(app) }

  override fun show(spec: NotifyPayload, onTap: (() -> Unit)?) = NotificationOverlay.show(spec, onTap)

  override fun openTarget(target: String) { NotifyTarget.open(app, target) }

  override fun doNotDisturb(): Boolean =
      (app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
          ?.let { it.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL } ?: false

  /** Unreadable settings count as quiet. */
  override fun quietHours(): Boolean = runCatching {
    DinnerQuiet.isQuiet(ChimeConfig.load(app), System.currentTimeMillis(), TimeZone.getDefault())
  }.getOrDefault(true)

  override fun imageAllowed(source: String): Boolean = NotifySources.image(source) != null

  override fun playSound(source: String, volume: Float): Boolean = SoundPlayer.play(app, source, volume)

  override fun stopAudio() {
    SoundPlayer.release()
    stopSpeech()
  }

  override fun stopSpeech() = SpokenAnnouncements.stopIfAny()
}

/** Where a tap, or Home Assistant's "Open" entity, may lead. */
internal object NotifyTarget {
  /**
   * Full URL (http/https → browser, homeassistant:// → HA), an installed package name, or a bare HA
   * dashboard path like "today-home/security". Returns true when a target navigation was accepted,
   * false for blank, unroutable or rejected input. An admitted timeout remains accepted because its
   * launch may still complete on main.
   */
  fun open(context: Context, payload: String): Boolean {
    val t = payload.trim()
    if (t.isBlank()) return false
    val pm = context.packageManager
    val intent = when {
      t.startsWith("http://") || t.startsWith("https://") || t.startsWith("homeassistant://") ->
          Intent(Intent.ACTION_VIEW, Uri.parse(t))
      else -> pm.getLaunchIntentForPackage(t) ?: run {
        val pkg = ScreensaverDismiss.installedHaPackage(context) ?: return false
        Intent(Intent.ACTION_VIEW, Uri.parse(ScreensaverDismiss.haDeepLink(t))).setPackage(pkg)
      }
    }
    return try {
      PinnedAppScreensaver.navigation {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        // Also when the photos were Home's own layer, which navigation doesn't dismiss. The target is open either way.
        runCatching { SleepScheduler.onReturnedToApp(context) }
        true
      }.optBoolean("ok")
    } catch (_: PinnedCommandPending) {
      Log.i("ImmortalNotify", "target navigation completion unconfirmed")
      true // Accepted navigation must not be treated as a rejected command to retry.
    }
  }
}
