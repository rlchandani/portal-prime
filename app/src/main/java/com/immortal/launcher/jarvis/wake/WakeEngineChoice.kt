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
  /** "Hey Jarvis" off on this Portal only (owner, 2026-12-06: Living Area, "I don't want it to … annoy my wife"). */
  const val OFF = "off"
  /** Listen-only room recording ([RoomCapture]); no engine runs and Jarvis never opens (consented 2026-12-08). */
  const val RECORD = "record"
  /** livekit-wakeword hey_jarvis on the openWakeWord capture/fire path ([LiveKitScorer]). */
  const val LIVEKIT = "livekit"
  private const val PREFS = "hearthpane_wake_engine"
  private const val KEY = "engine"

  /** The engine to run: an explicit choice wins; with none, the build flag decides. Pure. */
  fun owwOn(buildFlag: Boolean, choice: String?): Boolean = when (choice) {
    OWW, LIVEKIT -> true
    MICRO, OFF, RECORD -> false
    else -> buildFlag
  }

  fun choice(context: Context): String? = prefs(context).getString(KEY, null)?.takeIf { it == OWW || it == MICRO || it == OFF || it == RECORD || it == LIVEKIT }

  /** Wake is switched off on this Portal: no engine runs and the mic is released ([WakePolicy.Facts.enabled]). */
  fun off(context: Context): Boolean = choice(context) == OFF

  fun recording(context: Context): Boolean = choice(context) == RECORD

  fun livekit(context: Context): Boolean = choice(context) == LIVEKIT

  fun owwOn(context: Context): Boolean = owwOn(BuildConfig.OWW_WAKE_ENABLED, choice(context))

  /**
   * Stores the engine (null = the build default) and nothing else. The person's switch is settled first
   * ([WakeHere.migrate]), so choosing an engine can never turn listening on.
   */
  fun choose(context: Context, engine: String?) {
    WakeHere.migrate(context)
    // Still open because the old choice can't be read: this choice must not settle it as On at the next start.
    if (!known(context) && !WakeHere.settled(context)) WakeHere.set(context, false)
    prefs(context).edit().putString(KEY, engine.orEmpty()).commit() // "" = the build default, and proof the file is whole
  }

  /** False when the stored choice was lost with a damaged file: it might have been the operator's off. */
  fun known(context: Context): Boolean = runCatching { prefs(context).contains(KEY) }.getOrDefault(false) ||
      WakeHereCopy.intact(WakeHereCopy.prefsFile(context, PREFS))

  fun apply(context: Context, body: JSONObject): JSONObject {
    val engine = body.optString("engine")
    when {
      body.optBoolean("clear") -> choose(context, null)
      engine == OWW || engine == MICRO || engine == OFF || engine == RECORD || engine == LIVEKIT -> choose(context, engine)
      body.has("engine") -> return status(context).put("error", "engine must be \"oww\", \"livekit\", \"micro\", \"off\" or \"record\"")
    }
    if (body.has("engine") || body.has("clear")) HearthpaneWake.refresh(context) // swap engines now
    return status(context)
  }

  private fun status(context: Context): JSONObject = JSONObject()
      .put("choice", choice(context) ?: JSONObject.NULL)
      .put("buildDefault", if (BuildConfig.OWW_WAKE_ENABLED) OWW else MICRO)
      .put("on", WakeHere.isOn(context))
      .put("switchProblem", WakeHere.state(context).problem ?: JSONObject.NULL)
      .put("running", if (!WakeHere.allowed(context)) OFF else if (recording(context)) RECORD else if (livekit(context)) LIVEKIT else if (owwOn(context)) OWW else MICRO)
      .put("decision", HearthpaneWake.decisionLabel())
      .put("captureCpuPct", WakeCpu.capturePercent ?: JSONObject.NULL)
      .put("processCpuPct", WakeCpu.processPercent ?: JSONObject.NULL)
      .put("capture", RoomCaptureFiles.status(context))
      .put("owwThreshold", OpenWakeWordWakeConfig.threshold(context).toDouble())

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
