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
 * Whether the staged stage-2 verifier ([WakeVerifierStore]) gates openWakeWord fires on this Portal: `enforce` (default
 * when one is staged), `shadow` (score and log every fire, block nothing) or `off`. Fleet `wake_verifier`
 * `{"mode": …}`; Portal-local like [WakeEngineChoice], so a bad verifier is backed out in seconds without a build.
 */
internal object WakeVerifierMode {
  const val ENFORCE = "enforce"
  const val SHADOW = "shadow"
  const val OFF = "off"
  private val MODES = setOf(ENFORCE, SHADOW, OFF)
  private const val PREFS = "hearthpane_wake_verifier"
  private const val KEY = "mode"

  fun mode(context: Context): String =
      prefs(context).getString(KEY, null)?.takeIf { it in MODES } ?: ENFORCE

  /** What the engine is built with: the verifier (null when off or none staged) and whether it blocks. */
  fun load(context: Context): Pair<WakeVerifier?, Boolean> {
    val mode = mode(context)
    if (mode == OFF) return null to false
    return WakeVerifierStore.load(context) to (mode == ENFORCE)
  }

  /** Changes when the mode or the staged file changes, so the engine rebuilds. */
  fun signature(context: Context): String =
      "${mode(context)}:${WakeVerifierStore.locate(context)?.let { "${it.length()}@${it.lastModified()}" } ?: "none"}:" +
          (SpeakerVerifier.locate(context)?.let { "${it.length()}@${it.lastModified()}" } ?: "none")

  fun apply(context: Context, body: JSONObject): JSONObject {
    val mode = body.optString("mode")
    if (mode in MODES) prefs(context).edit().putString(KEY, mode).apply()
    else if (body.has("mode")) return status(context).put("error", "mode must be enforce, shadow or off")
    HearthpaneWake.refresh(context) // rebuild with the new mode / a freshly staged file
    return status(context)
  }

  private fun status(context: Context): JSONObject {
    val speaker = SpeakerProfileStore.load(context)
    return WakeVerifierStatus.json(mode(context), WakeEngineChoice.livekit(context), WakeVerifierStore.load(context)?.threshold,
        speaker?.threshold, speaker?.people?.size ?: 0)
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
