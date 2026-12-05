/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import com.immortal.launcher.BuildConfig
import org.json.JSONObject

/**
 * Which wake engine this Portal runs, chosen per Portal over the authenticated fleet agent
 * (`POST /action {"action":"wake_engine","engine":"oww"|"micro"}`, `{"clear":true}` back to the build default).
 *
 * The openWakeWord engine and its models ship in every build; only the build flag decided whether it ran, so a trial on
 * one Portal meant a special build the next OTA overwrote (owner, 2026-12-05: "go with the Family Area Portal").
 * Portal-local, never synced: each room is switched on its own. Like [WakeThresholdTune].
 */
internal object WakeEngineChoice {
  const val OWW = "oww"
  const val MICRO = "micro"
  private const val PREFS = "hearthpane_wake_engine"
  private const val KEY = "engine"

  /** The engine to run: an explicit choice wins; with none, the build flag decides. Pure. */
  fun owwOn(buildFlag: Boolean, choice: String?): Boolean = when (choice) {
    OWW -> true
    MICRO -> false
    else -> buildFlag
  }

  fun choice(context: Context): String? = prefs(context).getString(KEY, null)?.takeIf { it == OWW || it == MICRO }

  fun owwOn(context: Context): Boolean = owwOn(BuildConfig.OWW_WAKE_ENABLED, choice(context))

  fun apply(context: Context, body: JSONObject): JSONObject {
    val engine = body.optString("engine")
    when {
      body.optBoolean("clear") -> prefs(context).edit().remove(KEY).apply()
      engine == OWW || engine == MICRO -> prefs(context).edit().putString(KEY, engine).apply()
      body.has("engine") -> return status(context).put("error", "engine must be \"oww\" or \"micro\"")
    }
    if (body.has("engine") || body.has("clear")) HearthpaneWake.refresh(context) // swap engines now
    return status(context)
  }

  private fun status(context: Context): JSONObject = JSONObject()
      .put("choice", choice(context) ?: JSONObject.NULL)
      .put("buildDefault", if (BuildConfig.OWW_WAKE_ENABLED) OWW else MICRO)
      .put("running", if (owwOn(context)) OWW else MICRO)
      .put("owwThreshold", OpenWakeWordWakeConfig.threshold(context).toDouble())

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
