/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import java.io.File
import org.json.JSONObject

/**
 * Config + identity for the [FleetAgentService] — the on-device WiFi management
 * agent that a laptop tool drives to deploy/update/configure a fleet of Portals.
 * Mirrors the [ImmortalSettings] prefs idiom.
 *
 * Two extra responsibilities beyond plain prefs, both to bridge the
 * shell-privileged provisioning kit (uid `shell`, which can't read our
 * app-private prefs):
 *  - When the kit asks (next point) we publish `{name, token, port, enabled}` to the
 *    EXTERNAL files dir (`…/files/fleet/agent.json`), which the shell can read, so the
 *    kit can record the token in its host-side inventory. Legacy-storage apps can read
 *    that folder too, so the copy is removed after a short window ([FleetManifest]);
 *    the token itself lives only in our private preferences.
 *  - We read a kit-written `…/files/fleet/provision.json` (`{name?, enabled?}`)
 *    on start/boot and apply it, then delete it. That's how the `--fleet`
 *    provisioning step names a device and turns the agent on without needing
 *    app-private access.
 *
 * The agent is OFF by default: an un-provisioned device never opens a port.
 */
object FleetConfig {
  private const val PREFS = "fleet_agent"
  const val DEFAULT_PORT = 8723
  private const val KV_PREFIX = "kv:"

  /** Logging must never decide whether a request is served (and isn't available in JVM tests). */
  private fun warn(message: String) { runCatching { Log.w("FleetConfig", message) } }

  @Volatile private var identityBackup: FleetIdentityBackup? = null

  private fun prefs(c: Context): SharedPreferences {
    val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (identityBackup == null) restoreIdentity(c, prefs)
    return prefs
  }

  /** Once per process: if the preferences came up without a token but we saved one, they were lost; put it back. */
  @Synchronized
  private fun restoreIdentity(c: Context, prefs: SharedPreferences) {
    if (identityBackup != null) return
    // noBackupFilesDir is null only on a JVM test mock; File(null, name) would write to the working directory.
    val backup = FleetIdentityBackup(c.noBackupFilesDir?.let { File(it, "fleet-identity.json") })
    FleetIdentityBackup.toRestore(prefs.getString("token", null), backup.load())?.let {
      warn("fleet preferences were lost; restored the saved identity")
      // Whether this token was ever readable by other apps was lost with the file, so assume it was.
      prefs.edit().putString("token", it.token).putBoolean("enabled", it.enabled)
          .putBoolean(FleetTokenRotation.ROTATION_DUE, true).commit()
    }
    identityBackup = backup
  }

  private fun saveIdentity(c: Context) {
    val prefs = prefs(c)
    val token = prefs.getString("token", null)?.takeIf { it.isNotBlank() } ?: return
    if (identityBackup?.save(FleetIdentity(token, prefs.getBoolean("enabled", false))) == false)
      warn("fleet identity copy not saved")
  }

  fun isEnabled(c: Context): Boolean = prefs(c).getBoolean("enabled", false)

  fun setEnabled(c: Context, on: Boolean) {
    prefs(c).edit().putBoolean("enabled", on).apply()
    saveIdentity(c)
  }

  /** Friendly device/room name shown in the fleet dashboard. Defaults to the model. */
  fun name(c: Context): String =
      prefs(c).getString("name", null)?.ifBlank { null } ?: (Build.MODEL ?: "Portal")

  /** Immutable name readback shared by the native settings row and remote schema. */
  data class NameSettings(val name: String)

  fun loadName(c: Context): NameSettings = NameSettings(name(c))

  fun observeName(c: Context, changed: () -> Unit): () -> Unit =
      observeSettingsPreferenceChanges(prefs(c), setOf("name"), changed)

  fun setName(c: Context, name: String) {
    prefs(c).edit().putString("name", name).apply()
  }

  fun port(c: Context): Int = prefs(c).getInt("port", DEFAULT_PORT)

  /**
   * The bearer token every request must carry. Generated once (SecureRandom, 32
   * hex chars) on first read and persisted, so it's stable for the kit/inventory.
   */
  @Synchronized
  fun token(c: Context): String {
    prefs(c).getString("token", null)?.let { if (it.isNotBlank()) return it.also { saveIdentity(c) } }
    val fresh = FleetTokenRotation.randomToken()
    // Committed, not applied: the kit may record this token and then kill the process.
    prefs(c).edit().putString("token", fresh).commit()
    saveIdentity(c)
    return fresh
  }

  /** True once the current token has been in shared storage and has not been rotated since. */
  fun tokenRotationDue(c: Context): Boolean = prefs(c).getBoolean(FleetTokenRotation.ROTATION_DUE, false)

  internal fun tokenRotation(c: Context) = FleetTokenRotation(
      prefs = { prefs(c) },
      currentToken = { token(c) },
      onRotated = { old -> saveIdentity(c); dropManifestHolding(c, old) })

  /** A copy of a retired token is useless, and would mislead a kit that reads it. */
  private fun dropManifestHolding(c: Context, retired: String) {
    val file = manifestFile(c)
    if (file.exists() && file.readText().contains(retired)) file.delete()
  }

  // --- free-form config bag (POST /config { "set": {...} }) ------------------
  // Arbitrary keys the laptop tool can push without a device release; an
  // allow-list in FleetRoutes additionally applies known keys to real subsystems.

  fun getValue(c: Context, key: String): String? = prefs(c).getString(KV_PREFIX + key, null)

  fun setValue(c: Context, key: String, value: String) {
    prefs(c).edit().putString(KV_PREFIX + key, value).apply()
  }

  fun allValues(c: Context): Map<String, String> {
    val out = mutableMapOf<String, String>()
    for ((k, v) in prefs(c).all) {
      if (k.startsWith(KV_PREFIX) && v is String) out[k.removePrefix(KV_PREFIX)] = v
    }
    return out
  }

  // --- external-files bridge for the provisioning kit ------------------------

  private fun fleetDir(c: Context) = File(c.getExternalFilesDir(null), "fleet")

  private fun manifestFile(c: Context) = File(fleetDir(c), "agent.json")

  /** Publish identity to the shell-readable manifest so the waiting kit can read the token. */
  private fun writeManifest(c: Context) {
    runCatching {
      fleetDir(c).mkdirs()
      if (prefs(c).contains("token")) markTokenExposed(c)
      val json =
          JSONObject()
              .put("name", name(c))
              .put("token", prefs(c).getString("token", "") ?: "")
              .put("port", port(c))
              .put("enabled", isEnabled(c))
      manifestFile(c).writeText(json.toString())
    }
  }

  /**
   * Remove the external token copy once the kit's window has passed, including the permanent one
   * older versions left behind. Returns the delay until it should be tried again, or null when done.
   */
  @Synchronized
  internal fun retireManifest(c: Context, now: Long = System.currentTimeMillis()): Long? =
      FleetManifest.retire(
          manifestFile(c),
          File(c.dataDir, "shared_prefs/$PREFS.xml"),
          prefs(c).getString("token", null),
          now,
          markExposed = { markTokenExposed(c) })

  private fun markTokenExposed(c: Context): Boolean =
      tokenRotationDue(c) || prefs(c).edit().putBoolean(FleetTokenRotation.ROTATION_DUE, true).commit()

  /**
   * Apply a kit-written `provision.json` (`{name?, enabled?}`) if present, then
   * delete it. Called from [FleetAgentService.ensureRunning] on start/boot.
   * Returns true if a file was found and consumed. One that can't be read (the kit may still be writing it) stays, with
   * nothing of it applied, and is tried again at the next start.
   */
  @Synchronized
  fun applyPendingProvisioning(c: Context): Boolean {
    val f = File(fleetDir(c), "provision.json")
    if (!f.exists()) return false
    val (name, enabled) = try {
      val o = JSONObject(f.readText())
      Pair(if (o.has("name")) o.getString("name") else null, if (o.has("enabled")) o.getBoolean("enabled") else null)
    } catch (e: Exception) {
      warn("provision.json can't be read; kept for the next start (${e.javaClass.simpleName})")
      return false
    }
    name?.let { setName(c, it) }
    enabled?.let { setEnabled(c, it) }
    // Once enabled, force a token to exist so the manifest carries it for the kit.
    if (isEnabled(c)) token(c)
    if (!f.delete()) warn("provision.json couldn't be deleted; it is applied again at the next start")
    writeManifest(c)
    return true
  }
}
