/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import org.json.JSONObject

/**
 * Operator-only LIVE override of the openWakeWord detection threshold, reachable only through the
 * authenticated Fleet agent (`POST /action {"action":"wake_threshold","value":0.6}`), like
 * [com.immortal.launcher.jarvis.wake.monitor.WakeMonitorDebug]. Portal-local, in its own private
 * SharedPreferences, never in the Portal UI, never synced.
 *
 * Why this exists: tuning the personalized "Hey Jarvis" head's recall/false-positive balance is an
 * on-device, per-household job (the owner's live voice scores differently than lab clips). A live knob
 * lets that be dialled in in seconds against real use, instead of a full rebuild+install per nudge.
 * [OpenWakeWordWakeConfig.threshold] reads this; a change calls [HearthpaneWake.refresh] so the running
 * detector picks it up at once.
 *
 * - `value` (Float in (0,1)): set the override. Persists until cleared.
 * - `clear` (true): drop the override and fall back to [OpenWakeWordWakeConfig.DEFAULT_THRESHOLD].
 */
internal object WakeThresholdTune {
  private const val PREFS = "hearthpane_wake_tune"
  private const val KEY = "threshold"

  /** The override in (0,1), or null when unset (use the compiled default). */
  fun override(context: Context): Float? {
    val v = prefs(context).getFloat(KEY, -1f)
    return if (v > 0f && v < 1f) v else null
  }

  fun apply(context: Context, body: JSONObject): JSONObject {
    if (body.optBoolean("clear")) {
      prefs(context).edit().remove(KEY).apply()
      HearthpaneWake.refresh(context)
    } else if (body.has("value")) {
      val v = body.optDouble("value", -1.0).toFloat()
      if (v > 0f && v < 1f) {
        prefs(context).edit().putFloat(KEY, v).apply()
        HearthpaneWake.refresh(context)
      }
    }
    return JSONObject()
        .put("override", override(context)?.toDouble() ?: JSONObject.NULL)
        .put("default", OpenWakeWordWakeConfig.DEFAULT_THRESHOLD.toDouble())
        .put("effective", OpenWakeWordWakeConfig.threshold(context).toDouble())
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
