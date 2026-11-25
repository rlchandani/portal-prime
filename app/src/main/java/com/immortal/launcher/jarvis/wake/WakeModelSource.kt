/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

/**
 * The pure "personal model, or bundled `hey_jarvis`?" decision, isolated from all I/O so it is JVM-tested. The caller
 * ([WakeWordModel.load]) does the reading — whether a sidecar manifest/model is on the device, the manifest's text, and
 * the sha-256 of the sidecar `.tflite` — and this folds those facts, plus which pre-gain this build runs, into one
 * choice with a reason to log.
 *
 * A personal model is used only when everything lines up: the manifest parses and validates, its gain stage matches the
 * build's, the model file is present, and its sha-256 matches the manifest. Any mismatch falls back to the bundled
 * model (never a crash) with a reason, so the owner can see in the log why a staged model was not taken.
 */
internal sealed interface WakeModelSource {
  /** Use the personal model the [manifest] describes, with its own [WakeScore] cutoff/window. */
  data class Custom(val manifest: WakeModelManifest) : WakeModelSource

  /** Use the bundled `hey_jarvis` model and this build's default [WakeScore]. [reason] is null when no custom file
   *  was present at all (the normal case, logged quietly) and a short explanation when a custom file was rejected. */
  data class Bundled(val reason: String?) : WakeModelSource

  companion object {
    /**
     * Choose a source.
     *
     * @param manifestJson the sidecar manifest's text, or null when no personal model is staged on the device.
     * @param modelSha256 the sha-256 (hex) of the sidecar `.tflite` actually on disk, or null when it is missing.
     * @param buildGainStage the pre-gain this build runs ([WakeModelManifest.GAIN_STAGE_AGC1] for the AGC build).
     */
    fun choose(manifestJson: String?, modelSha256: String?, buildGainStage: String): WakeModelSource {
      if (manifestJson == null) return Bundled(null)
      val manifest = WakeModelManifest.parse(manifestJson)
          ?: return Bundled("personal wake manifest invalid")
      if (manifest.gainStage != buildGainStage) {
        return Bundled("personal wake model trained for gain '${manifest.gainStage}', build runs '$buildGainStage'")
      }
      if (modelSha256 == null) return Bundled("personal wake model file missing")
      if (!modelSha256.equals(manifest.sha256, ignoreCase = true)) {
        return Bundled("personal wake model sha-256 does not match its manifest")
      }
      return Custom(manifest)
    }

    /**
     * Pick which staged personal model to use for the [selected] wake word, from the models that already passed
     * [choose] ([staged], the valid [Custom]s on disk; invalid ones are logged and dropped by the caller). Prefer
     * the one whose manifest names [selected]; if the owner staged only the *other* word's personal model, use that
     * rather than regress to bundled; when none is staged, [Bundled] with no reason (the quiet common case).
     */
    fun pick(selected: WakeWord, staged: List<Custom>): WakeModelSource =
        staged.firstOrNull { WakeWord.fromManifestWord(it.manifest.wakeWord) == selected }
            ?: staged.firstOrNull()
            ?: Bundled(null)
  }
}
