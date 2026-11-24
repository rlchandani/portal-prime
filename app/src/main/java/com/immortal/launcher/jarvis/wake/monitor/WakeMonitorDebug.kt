/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.monitor

import android.content.Context
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import com.immortal.launcher.jarvis.wake.WakeWord
import org.json.JSONObject

/**
 * The operator switch for wake-monitor (dry-run) mode, reachable only through the authenticated Fleet agent
 * (`POST /action {"action":"wake_monitor_mode", …}`), like `jarvis_memory_debug`. Its state lives in a private
 * SharedPreferences of its own — never the synced [com.immortal.launcher.jarvis.wake.JarvisWakeConfig] domain — so it
 * is Portal-local, never in the Portal UI and never synced to the rest of the household.
 *
 * - `enabled`: turn the dry-run measurement on or off (persists until cleared). While on, the detector runs exactly as
 *   normal but never opens Jarvis; it logs the score envelope and saves near-miss snippets under [WakeMonitorPlan.DIR].
 * The answer is counts and the on-disk path only: never anything said, no labels or ids.
 */
internal object WakeMonitorDebug {
  private const val PREFS = "hearthpane_wake_monitor"
  private const val KEY_ENABLED = "enabled"

  /** Whether the dry-run measurement is on. Read by [HearthpaneWake] when it builds the capture mic. */
  fun isOn(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

  fun apply(context: Context, body: JSONObject): JSONObject {
    if (body.has("enabled")) {
      prefs(context).edit().putBoolean(KEY_ENABLED, body.optBoolean("enabled")).apply()
      HearthpaneWake.refresh(context) // rebuild the mic in the new mode at once
    }
    return status(context)
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  private fun status(context: Context): JSONObject {
    val monitor = WakeMonitor.open(context)
    return JSONObject()
        .put("enabled", isOn(context))
        .put("wakeWord", WakeWord.current(context).setting)
        .put("probe", WakeMonitorPlan.PROBE_CUTOFF.toDouble())
        .put("snippets", monitor?.clipCount() ?: 0)
        .put("usedBytes", monitor?.usedBytes() ?: 0L)
        .put("capBytes", WakeMonitorPlan.QUOTA_BYTES)
        .put("path", WakeMonitor.path(context))
  }
}
