/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Read-only device diagnostics + logcat for the fleet agent — a safe stand-in for
 * a raw remote shell. Commands run as the app uid (no privileged operations) and
 * come from a FIXED allow-list, so this can't be turned into arbitrary remote code
 * execution. `logcat` needs the `READ_LOGS` permission (a *development* permission
 * the provisioning kit grants via `pm grant`) to see system-wide logs; without it
 * the app sees only its own.
 */
object FleetDiag {

  /**
   * A small snapshot of device health. Commands are chosen to work for an app uid
   * on these Portals — `uptime` already carries the load average, and SELinux
   * denies an app `/proc/loadavg`. Anything that is denied degrades to an
   * "error: …" string rather than failing the whole call.
   */
  fun snapshot(context: Context? = null): JSONObject =
      JSONObject()
          .put("ok", true)
          .put("uptime", exec(arrayOf("uptime")).trim())
          .put("storage", exec(arrayOf("df", "-h")).trim())
          .put("meminfo", exec(arrayOf("cat", "/proc/meminfo"), maxBytes = 8 * 1024).trim())
          .apply {
            if (context != null) put("hardware", hardware(context))
          }

  /** Passive capability check: no sensor subscription, camera access or account data. */
  private fun hardware(context: Context): JSONObject = JSONObject()
      .put("board", Build.BOARD)
      .put("hardware", Build.HARDWARE)
      .put("cpuCores", Runtime.getRuntime().availableProcessors())
      .put("appApkPath", context.applicationInfo?.sourceDir ?: JSONObject.NULL)
      .put("lightSensor", runCatching {
        (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)
            ?.getDefaultSensor(Sensor.TYPE_LIGHT)?.let {
              JSONObject().put("name", it.name).put("vendor", it.vendor)
                  .put("reportingMode", it.reportingMode).put("powerMa", it.power)
            }
      }.getOrNull() ?: JSONObject.NULL)
      .put("nightClockObservers", JSONArray().apply {
        val now = SystemClock.uptimeMillis()
        DarkRoomObserver.diagnostics().forEach { state ->
          put(JSONObject().put("host", state.host).put("sensorAvailable", state.available)
              .put("requested", state.requested).put("registered", state.registered)
              .put("lux", state.lux ?: JSONObject.NULL).put("readings", state.readings)
              .put("receiptAgeMs", state.receiptUptimeMs?.let { (now - it).coerceAtLeast(0) } ?: JSONObject.NULL)
              .put("night", state.night).put("darkLux", state.darkLux)
              .put("settleRemainingMs", state.deadlineUptimeMs?.let { (it - now).coerceAtLeast(0) } ?: JSONObject.NULL))
        }
      })

  /** Bounded number of recent logcat lines (text). Clamped so a request can't pull
   *  an unbounded dump into memory; [FleetRoutes] streams larger pulls directly.
   *  Addresses in it come without their passwords and keys ([LogAddresses]). */
  fun logcat(lines: Int): String = LogAddresses.redact(
      exec(arrayOf("logcat", "-d", "-t", "${lines.coerceIn(1, 20_000)}"), maxBytes = 4 * 1024 * 1024))

  /**
   * Run a fixed command, capturing stdout+stderr up to [maxBytes]. Best-effort:
   * returns an "error: …" string rather than throwing, so a missing binary or a
   * permission denial degrades gracefully.
   */
  private fun exec(cmd: Array<String>, maxBytes: Int = 256 * 1024): String =
      runCatching {
            val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            try {
              // At the cap, close the pipe before waiting so a blocked writer can exit.
              val out = p.inputStream.use { it.readCapped(maxBytes) }
              p.waitFor()
              out
            } finally {
              p.destroy()
            }
          }
          .getOrElse { "error: ${it.message ?: it.javaClass.simpleName}" }

  private fun java.io.InputStream.readCapped(maxBytes: Int): String {
    val buf = ByteArray(minOf(maxBytes, 64 * 1024))
    val acc = java.io.ByteArrayOutputStream()
    while (acc.size() < maxBytes) {
      val n = read(buf, 0, minOf(buf.size, maxBytes - acc.size()))
      if (n == -1) break
      acc.write(buf, 0, n)
    }
    return acc.toString("UTF-8")
  }
}
