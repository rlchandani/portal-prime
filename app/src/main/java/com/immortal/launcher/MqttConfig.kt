/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import java.security.SecureRandom

/**
 * Config for the [MqttService] — the on-device MQTT publisher that exposes this Portal
 * to Home Assistant via MQTT Discovery. Mirrors the [FleetConfig] / [ImmortalSettings]
 * prefs idiom.
 *
 * Off by default: an un-configured device never opens a connection. The HA device name
 * is shared with the fleet agent ([FleetConfig.name]) so a Portal shows up under one name
 * everywhere.
 */
object MqttConfig {
  private const val PREFS = "mqtt_publisher"
  const val DEFAULT_PORT = 1883
  const val DEFAULT_TLS_PORT = 8883

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun isEnabled(c: Context): Boolean = prefs(c).getBoolean("enabled", false)

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean("enabled", on).apply()

  fun host(c: Context): String = prefs(c).getString("host", "")?.trim().orEmpty()

  fun setHost(c: Context, v: String) = prefs(c).edit().putString("host", v.trim()).apply()

  fun port(c: Context): Int = prefs(c).getInt("port", DEFAULT_PORT)

  fun setPort(c: Context, p: Int) =
      prefs(c).edit().putInt("port", if (p in 1..65535) p else DEFAULT_PORT).apply()

  fun username(c: Context): String = prefs(c).getString("username", "")?.trim().orEmpty()

  fun setUsername(c: Context, v: String) = prefs(c).edit().putString("username", v.trim()).apply()

  fun password(c: Context): String = prefs(c).getString("password", "").orEmpty()

  fun setPassword(c: Context, v: String) = prefs(c).edit().putString("password", v).apply()

  /** Wrap the broker connection in TLS (e.g. Mosquitto behind a reverse proxy on 8883). */
  fun useTls(c: Context): Boolean = prefs(c).getBoolean("use_tls", false)

  fun setUseTls(c: Context, on: Boolean) = prefs(c).edit().putBoolean("use_tls", on).apply()

  /**
   * Verify the broker's certificate (chain + hostname) when [useTls] is on. Default true —
   * turn off only for self-signed certs you can't add to the device trust store. Ignored
   * when TLS is off.
   */
  fun validateCert(c: Context): Boolean = prefs(c).getBoolean("validate_cert", true)

  fun setValidateCert(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("validate_cert", on).apply()

  /** "Extra sensors and volume" ([MqttExtra]). Off by default; does nothing while [isEnabled] is off. */
  fun extraEntities(c: Context): Boolean = prefs(c).getBoolean("extra_entities", false)

  fun setExtraEntities(c: Context, on: Boolean) = prefs(c).edit().putBoolean("extra_entities", on).apply()

  /**
   * The [MqttExtra] keys last left on the broker as retained messages. Kept so that switching the
   * setting off while the broker is unreachable still cleans up at the next connection. A key goes
   * only when the broker has answered after being told to drop it.
   */
  internal fun publishedExtras(c: Context): Set<String> =
      prefs(c).getStringSet("published_extras", null)?.toSet().orEmpty()

  internal fun setPublishedExtras(c: Context, keys: Set<String>) =
      prefs(c).edit().putStringSet("published_extras", keys).apply()

  /** True once a broker host is set — the publisher stays idle until then. */
  fun isConfigured(c: Context): Boolean = host(c).isNotBlank()

  /**
   * A stable per-device id used in MQTT topics and the HA `unique_id` / device-registry
   * identifiers. Generated once (SecureRandom, 16 hex chars) and persisted, so the HA
   * device survives reinstalls of the broker but stays unique across a fleet.
   */
  fun deviceId(c: Context): String {
    prefs(c).getString("device_id", null)?.let { if (it.isNotBlank()) return it }
    val bytes = ByteArray(8)
    SecureRandom().nextBytes(bytes)
    val id = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    prefs(c).edit().putString("device_id", id).apply()
    return id
  }
}

/** Everything one broker connection depends on: when any of it changes, the connection is remade. */
internal data class MqttEndpoint(
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val useTls: Boolean,
    val validateCert: Boolean,
) {
  /** Never the login: this could end up in a log line. */
  override fun toString(): String = "$host:$port"

  companion object {
    fun load(c: Context) =
        MqttEndpoint(MqttConfig.host(c), MqttConfig.port(c), MqttConfig.username(c), MqttConfig.password(c),
            MqttConfig.useTls(c), MqttConfig.validateCert(c))
  }
}
