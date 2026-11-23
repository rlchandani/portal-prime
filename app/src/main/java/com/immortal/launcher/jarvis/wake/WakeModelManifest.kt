/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONObject

/**
 * An ESPHome-style manifest that ships next to a personal (per-Portal) `.tflite` wake model, parsed and validated
 * into an immutable value. It carries the model's own calibrated [WakeScore] settings ([cutoff]/[window]), the pre-gain
 * it was trained through ([gainStage]), and the facts needed to prove the sidecar `.tflite` is the one it describes
 * ([sha256]) and runs on the frontend this build already validated ([inputShape], [scale], [zeroPoint]).
 *
 * The personal model is never bundled, committed or synced: it is side-loaded onto the owner's own Portals and is
 * licensed for personal use only (see wake/NOTICES.txt). Pure; [parse] never throws and returns null on anything out
 * of contract, so the detector can log once and fall back to the bundled `hey_jarvis` model.
 */
internal data class WakeModelManifest(
    val wakeWord: String,
    val cutoff: Float,
    val window: Int,
    val gainStage: String,
    val featureStepSize: Int,
    val inputShape: List<Int>,
    val scale: Double,
    val zeroPoint: Int,
    val sha256: String,
) {
  companion object {
    /** The `wake-agc` branch's adaptive pre-gain ([WakeAgc]). */
    const val GAIN_STAGE_AGC1 = "agc1"
    /** `main`'s fixed ×32 pre-gain. A model trained through one stage is miscalibrated for the other. */
    const val GAIN_STAGE_FIXED32 = "fixed32"

    /** The device [MicroFrontend]/[WakeFeatures] contract: `[1, stride 3, 40 channels]`, one 10 ms step per frame. */
    val EXPECTED_INPUT_SHAPE = listOf(1, 3, MicroFilterbank.CHANNELS)
    const val EXPECTED_FEATURE_STEP_MS = 10
    /** [WakeScore] keeps a short ring of recent outputs; a larger window would only add latency with no recall. */
    const val MAX_WINDOW = 15

    private val GAIN_STAGES = setOf(GAIN_STAGE_AGC1, GAIN_STAGE_FIXED32)

    /**
     * Parse and validate [json]. Returns null (never throws) when a field is missing, the wrong type, or out of
     * contract: feature step must be 10 ms, input shape exactly `[1, 3, 40]`, gain stage a known one, cutoff in
     * `(0, 1]`, window in `1..`[MAX_WINDOW], scale positive, and a non-blank sha-256.
     */
    fun parse(json: String): WakeModelManifest? = runCatching {
      val root = JSONObject(json)
      val micro = root.getJSONObject("micro")
      val quant = root.getJSONObject("input_quantization")
      val shapeJson = root.getJSONArray("input_shape")
      val shape = List(shapeJson.length()) { shapeJson.getInt(it) }
      val manifest = WakeModelManifest(
          wakeWord = root.getString("wake_word"),
          cutoff = micro.getDouble("probability_cutoff").toFloat(),
          window = micro.getInt("sliding_window_size"),
          gainStage = root.getString("gain_stage"),
          featureStepSize = micro.getInt("feature_step_size"),
          inputShape = shape,
          scale = quant.getDouble("scale"),
          zeroPoint = quant.getInt("zero_point"),
          sha256 = root.getString("sha256"),
      )
      if (manifest.isValid()) manifest else null
    }.getOrNull()
  }

  private fun isValid(): Boolean =
      featureStepSize == EXPECTED_FEATURE_STEP_MS &&
          inputShape == EXPECTED_INPUT_SHAPE &&
          gainStage in GAIN_STAGES &&
          cutoff > 0f && cutoff <= 1f &&
          window in 1..MAX_WINDOW &&
          scale > 0.0 &&
          sha256.isNotBlank()

  /** The [WakeScore] template this model was calibrated for: its own cutoff and window, not the bundled defaults. */
  fun score(): WakeScore = WakeScore(window = window, cutoff = cutoff)

  /** The model's input stride (frames per model call); the device frontend produces [EXPECTED_FEATURE_STEP_MS] frames. */
  val stride: Int get() = inputShape[1]
}
