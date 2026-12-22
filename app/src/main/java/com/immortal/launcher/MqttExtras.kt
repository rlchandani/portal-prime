/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * The live half of [MqttExtra]: watches volume, mutes and the room sensors, and hands changed values
 * to [publish] on the [outbox] thread. Runs only while a broker is connected and the setting is on.
 *
 * Everything is event-driven (system broadcasts and on-change sensors). It opens no microphone and no
 * camera; the microphone entity is the system's mute flag, not the hardware privacy switch, which
 * Android gives an ordinary app no way to read.
 */
internal class MqttExtras(
    private val context: Context,
    private val outbox: MqttOutbox,
    private val main: Handler,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val publish: (MqttExtra, String) -> Unit,
) {
  private val audio by lazy { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }
  private val sensors by lazy { context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager }
  private val volume by lazy { MusicVolume(context) }
  private val gate = MqttStateGate() // touched on the outbox thread only
  @Volatile
  var running = false
    private set

  private val audioReceiver =
      object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = refreshAudio()
      }

  private val sensorListener =
      object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
          val kind = SENSOR_TYPES.entries.firstOrNull { it.value == event.sensor.type }?.key ?: return
          val value = event.values.firstOrNull()?.toDouble() ?: return
          outbox.send { offerReading(kind, value) }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
      }

  /** The entities this Portal can really back. */
  fun available(): Set<MqttExtra> = buildSet {
    if (volumeIsAudible()) {
      add(MqttExtra.VOLUME)
      add(MqttExtra.SPEAKER_MUTE)
    }
    if (audio != null) add(MqttExtra.MIC_MUTE)
    SENSOR_TYPES.forEach { (kind, type) -> if (sensors?.getDefaultSensor(type) != null) add(kind) }
  }

  fun maxVolume(): Int = volume.read().maxStep

  /** Start watching. [connected] is checked under the same lock as [stop], so neither can outrun the other. */
  @Synchronized
  fun start(connected: () -> Boolean) {
    if (running || !connected()) return
    running = true
    outbox.send { gate.reset() }
    runCatching {
          ContextCompat.registerReceiver(context, audioReceiver,
              IntentFilter().apply { AUDIO_ACTIONS.forEach(::addAction) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        .onFailure { Log.w(TAG, "audio receiver registration failed", it) }
    SENSOR_TYPES.forEach { (kind, type) ->
      val sensor = sensors?.getDefaultSensor(type) ?: return@forEach
      runCatching { sensors?.registerListener(sensorListener, sensor, SENSOR_PERIOD_US, main) }
          .onFailure { Log.w(TAG, "couldn't watch ${kind.key}", it) }
    }
    refreshAudio()
  }

  @Synchronized
  fun stop() {
    if (!running) return
    running = false
    runCatching { context.unregisterReceiver(audioReceiver) }
    runCatching { sensors?.unregisterListener(sensorListener) }
  }

  /** Re-read volume and mutes. Unchanged values send nothing, so the heartbeat may call this freely. */
  fun refreshAudio() {
    if (!running) return
    outbox.send {
      val am = audio ?: return@send
      if (volumeIsAudible()) {
        offer(MqttExtra.VOLUME, volume.read().step.toString(), AUDIO_GAP_MS)
        offer(MqttExtra.SPEAKER_MUTE, onOff(am.isStreamMute(AudioManager.STREAM_MUSIC)), AUDIO_GAP_MS)
      }
      offer(MqttExtra.MIC_MUTE, onOff(am.isMicrophoneMute), AUDIO_GAP_MS)
    }
  }

  /** Run a volume command. Returns false when [key] is not one of ours or the setting is off. */
  fun handle(key: String, payload: String): Boolean {
    if (!running || !volumeIsAudible()) return false
    when (val command = MqttExtraEntities.command(key, payload, maxVolume())) {
      is MqttExtraEntities.Command.Volume -> volume.setStep(command.step)
      is MqttExtraEntities.Command.SpeakerMute ->
          audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC,
              if (command.muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
      null -> return false
    }
    refreshAudio()
    return true
  }

  private fun offerReading(kind: MqttExtra, value: Double) {
    val text = MqttAmbientPolicy.format(kind, value) ?: return
    val gap = MqttAmbientPolicy.gapMs(kind, gate.sent(kind.key)?.toDoubleOrNull(), value)
    if (gap == null) gate.cancel(kind.key) else offer(kind, text, gap)
  }

  private fun offer(entity: MqttExtra, value: String, gapMs: Long) {
    if (!running) return
    val wait = gate.offer(entity.key, value, now(), gapMs) ?: return
    if (wait == 0L) flush(entity) else outbox.send(wait) { flush(entity) }
  }

  private fun flush(entity: MqttExtra) {
    if (running) gate.take(entity.key, now())?.let { publish(entity, it) }
  }

  /**
   * On a Portal TV the sound leaves over HDMI at full scale and the TV owns the loudness, so the
   * stream volume moves but nothing gets louder (upstream #192). Don't offer a control that lies.
   */
  private fun volumeIsAudible(): Boolean {
    val am = audio ?: return false
    return !am.isVolumeFixed &&
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { it.type == AudioDeviceInfo.TYPE_HDMI }
  }

  private fun onOff(on: Boolean) = if (on) "ON" else "OFF"

  private companion object {
    const val TAG = "ImmortalMqtt"
    const val AUDIO_GAP_MS = 500L
    /** A hint, as in [DarkRoomObserver]: once a second is plenty for a room. */
    const val SENSOR_PERIOD_US = 1_000_000

    /** Hidden or API 28+ AudioManager constants; an action a platform lacks simply never fires. */
    val AUDIO_ACTIONS = listOf("android.media.VOLUME_CHANGED_ACTION", "android.media.STREAM_MUTE_CHANGED_ACTION",
        "android.media.action.MICROPHONE_MUTE_CHANGED")
    val SENSOR_TYPES = linkedMapOf(
        MqttExtra.ILLUMINANCE to Sensor.TYPE_LIGHT,
        MqttExtra.TEMPERATURE to Sensor.TYPE_AMBIENT_TEMPERATURE,
        MqttExtra.HUMIDITY to Sensor.TYPE_RELATIVE_HUMIDITY,
        MqttExtra.PRESSURE to Sensor.TYPE_PRESSURE)
  }
}
