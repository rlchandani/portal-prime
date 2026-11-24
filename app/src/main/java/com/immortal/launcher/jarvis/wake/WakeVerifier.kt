/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp

/**
 * The owner-specific stage-2 wake verifier: a tiny logistic-regression confirmer that runs AFTER microWakeWord fires
 * and passes [WakeFireGate], to separate the owner's real "Hey Jarvis" from conversation/ambient that false-fired
 * stage 1 (a flat stage-1 threshold cannot — real wakes and false fires overlap in model score). It scores one
 * ~1.5 s window: [VerifierFeatures] extracts a 109-dim vector, it is standardised with the scaler and run through the
 * sigmoid, and the wake is confirmed only when the score clears [threshold].
 *
 * The model is portable numbers only (scaler mean/std + LR coef/intercept + threshold) exported by
 * wake-train/verifier/train_verifier.py into `wake/verifier.json`. It is owner-specific and never bundled, committed,
 * synced or shipped (trained on the owner's own voice); it is staged by hand like the personal wake model
 * ([WakeVerifierStore]). With no verifier staged the detector is stage-1 only — no regression. Immutable; its
 * [VerifierFeatures] is not thread-safe, so one capture thread owns a verifier.
 */
internal class WakeVerifier private constructor(
    private val mean: DoubleArray,
    private val std: DoubleArray,
    private val coef: DoubleArray,
    private val intercept: Double,
    /** Confirm when the sigmoid score is >= this. Independent of the stage-1 manifest cutoff; tune via the JSON. */
    val threshold: Double,
) {
  private val features = VerifierFeatures()

  /** Sigmoid probability that [window] (16 kHz PCM in [-1, 1], ~1.5 s) is the owner's wake word. */
  fun score(window: FloatArray): Double = scoreVector(features.extract(window))

  /** Score a pre-extracted 109-dim feature vector (standardize + logistic sigmoid). Exposed for tests. */
  fun scoreVector(vector: DoubleArray): Double {
    var z = intercept
    for (i in vector.indices) z += coef[i] * ((vector[i] - mean[i]) / std[i])
    return 1.0 / (1.0 + exp(-z))
  }

  /** True when [window]'s score clears [threshold] — the stage-2 confirmation. */
  fun confirms(window: FloatArray): Boolean = score(window) >= threshold

  companion object {
    const val DIM = VerifierFeatures.DIM

    /**
     * Parse the portable verifier JSON, or null when it is malformed or off-contract (wrong dimension, non-positive
     * scaler std, threshold outside (0, 1]). Never throws: a bad file must leave the detector on stage-1 only.
     */
    fun fromJson(json: String): WakeVerifier? = runCatching {
      val root = JSONObject(json)
      val mean = doubles(root.getJSONArray("scaler_mean"))
      val std = doubles(root.getJSONArray("scaler_std"))
      val coef = doubles(root.getJSONArray("lr_coef"))
      val intercept = root.getDouble("lr_intercept")
      val threshold = root.getDouble("recommended_threshold")
      if (mean.size != DIM || std.size != DIM || coef.size != DIM) return null
      if (std.any { it <= 0.0 } || threshold <= 0.0 || threshold > 1.0) return null
      WakeVerifier(mean, std, coef, intercept, threshold)
    }.getOrNull()

    private fun doubles(array: JSONArray): DoubleArray = DoubleArray(array.length()) { array.getDouble(it) }
  }
}
