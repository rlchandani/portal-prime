/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject

/**
 * The entities behind "Extra sensors and volume" ([MqttConfig.extraEntities]). [key] is the topic
 * segment and the end of the HA `unique_id`: never rename one, or households lose its history.
 */
internal enum class MqttExtra(
    val component: String,
    val key: String,
    val title: String,
    val icon: String? = null,
    val deviceClass: String? = null,
    val unit: String? = null,
) {
  VOLUME("number", "media_volume", "Media volume", icon = "mdi:volume-high"),
  SPEAKER_MUTE("switch", "speaker_mute", "Speaker mute", icon = "mdi:volume-off"),
  /** Read-only on purpose: Home Assistant may see that the mic is muted, never change it. */
  MIC_MUTE("binary_sensor", "mic_mute", "Microphone muted", icon = "mdi:microphone-off"),
  ILLUMINANCE("sensor", "illuminance", "Ambient light", deviceClass = "illuminance", unit = "lx"),
  TEMPERATURE("sensor", "temperature", "Temperature", deviceClass = "temperature", unit = "°C"),
  HUMIDITY("sensor", "humidity", "Humidity", deviceClass = "humidity", unit = "%"),
  PRESSURE("sensor", "pressure", "Pressure", deviceClass = "atmospheric_pressure", unit = "hPa"),
}

/** Pure topics, discovery payloads and command rules for [MqttExtra]. */
internal object MqttExtraEntities {
  /** What one connection (or one flip of the switch) has to send. */
  data class Plan(val publish: List<MqttExtra>, val clear: List<MqttExtra>)

  /**
   * [published] is what this Portal last left on the broker. Only those are ever cleared, so a Portal
   * that never used the feature sends nothing about it.
   */
  fun plan(enabled: Boolean, available: Set<MqttExtra>, published: Set<String>): Plan {
    val publish = if (enabled) MqttExtra.entries.filter { it in available } else emptyList()
    return Plan(publish, MqttExtra.entries.filter { it.key in published && it !in publish })
  }

  fun configTopic(entity: MqttExtra, id: String): String =
      "homeassistant/${entity.component}/immortal_$id/${entity.key}/config"

  fun stateTopic(entity: MqttExtra, id: String): String = "immortal/$id/${entity.key}/state"

  fun config(entity: MqttExtra, id: String, device: JSONObject, maxVolume: Int): JSONObject {
    val cfg =
        JSONObject()
            .put("name", entity.title)
            .put("unique_id", "immortal_${id}_${entity.key}")
            .put("device", device)
            .put("state_topic", stateTopic(entity, id))
            .put("availability_topic", "immortal/$id/availability")
    entity.icon?.let { cfg.put("icon", it) }
    entity.deviceClass?.let { cfg.put("device_class", it) }
    entity.unit?.let { cfg.put("unit_of_measurement", it).put("state_class", "measurement") }
    val command = "immortal/$id/${entity.key}/set"
    return when (entity) {
      MqttExtra.VOLUME ->
          cfg.put("command_topic", command).put("mode", "slider").put("min", 0).put("max", maxVolume).put("step", 1)
      MqttExtra.SPEAKER_MUTE -> cfg.put("command_topic", command).put("payload_on", "ON").put("payload_off", "OFF")
      MqttExtra.MIC_MUTE -> cfg.put("payload_on", "ON").put("payload_off", "OFF")
      else -> cfg
    }
  }

  sealed interface Command {
    data class Volume(val step: Int) : Command
    data class SpeakerMute(val muted: Boolean) : Command
  }

  /** The command to run, or null to ignore it. There is deliberately none for the microphone. */
  fun command(key: String, payload: String, maxVolume: Int): Command? =
      when (key) {
        MqttExtra.VOLUME.key ->
            payload.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                ?.let { Command.Volume(Math.round(it.coerceIn(0.0, maxVolume.toDouble())).toInt()) }
        MqttExtra.SPEAKER_MUTE.key ->
            when (payload.trim().uppercase()) {
              "ON" -> Command.SpeakerMute(true)
              "OFF" -> Command.SpeakerMute(false)
              else -> null
            }
        else -> null
      }
}
