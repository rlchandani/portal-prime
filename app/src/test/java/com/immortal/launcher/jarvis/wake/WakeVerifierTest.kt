/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp

/** The verifier's JSON contract and its standardize-then-sigmoid scoring, independent of the DSP front end. */
class WakeVerifierTest {
  /** mean=0, std=1, coef picks dimension 0 only, intercept 0: score = sigmoid(vector[0]). */
  private fun identityJson(threshold: Double = 0.5): String {
    val coef = DoubleArray(WakeVerifier.DIM) { if (it == 0) 1.0 else 0.0 }
    return JSONObject().apply {
      put("kind", "wake_stage2_verifier")
      put("scaler_mean", JSONArray(DoubleArray(WakeVerifier.DIM) { 0.0 }.toList()))
      put("scaler_std", JSONArray(DoubleArray(WakeVerifier.DIM) { 1.0 }.toList()))
      put("lr_coef", JSONArray(coef.toList()))
      put("lr_intercept", 0.0)
      put("recommended_threshold", threshold)
    }.toString()
  }

  @Test fun scoresStandardizeThenSigmoid() {
    val v = WakeVerifier.fromJson(identityJson())!!
    val vec = DoubleArray(WakeVerifier.DIM) { 0.0 }
    vec[0] = 2.0
    assertEquals(1.0 / (1.0 + exp(-2.0)), v.scoreVector(vec), 1e-12)
    vec[0] = 0.0
    assertEquals(0.5, v.scoreVector(vec), 1e-12)
  }

  @Test fun standardizesWithMeanAndStd() {
    val json = JSONObject(identityJson()).apply {
      put("scaler_mean", JSONArray(DoubleArray(WakeVerifier.DIM) { if (it == 0) 3.0 else 0.0 }.toList()))
      put("scaler_std", JSONArray(DoubleArray(WakeVerifier.DIM) { if (it == 0) 2.0 else 1.0 }.toList()))
    }.toString()
    val v = WakeVerifier.fromJson(json)!!
    val vec = DoubleArray(WakeVerifier.DIM) { 0.0 }
    vec[0] = 7.0 // standardized -> (7-3)/2 = 2
    assertEquals(1.0 / (1.0 + exp(-2.0)), v.scoreVector(vec), 1e-12)
  }

  @Test fun parsesThreshold() {
    assertEquals(0.901, WakeVerifier.fromJson(identityJson(0.901))!!.threshold, 1e-12)
  }

  @Test fun rejectsOffContractJson() {
    assertNull("bad json", WakeVerifier.fromJson("not json"))
    assertNull("empty", WakeVerifier.fromJson(""))
    // wrong dimension
    val shortCoef = JSONObject(identityJson()).apply {
      put("lr_coef", JSONArray(DoubleArray(5) { 0.0 }.toList()))
    }.toString()
    assertNull("wrong dim", WakeVerifier.fromJson(shortCoef))
    // non-positive std
    val badStd = JSONObject(identityJson()).apply {
      put("scaler_std", JSONArray(DoubleArray(WakeVerifier.DIM) { if (it == 0) 0.0 else 1.0 }.toList()))
    }.toString()
    assertNull("zero std", WakeVerifier.fromJson(badStd))
    assertNull("threshold 0", WakeVerifier.fromJson(identityJson(0.0)))
    assertNull("threshold >1", WakeVerifier.fromJson(identityJson(1.5)))
    assertNotNull("threshold 1 ok", WakeVerifier.fromJson(identityJson(1.0)))
  }

  @Test fun gateConfirmsWithoutVerifier() {
    assertEquals(WakeVerifyGate.Decision.Confirm, WakeVerifyGate.decide(score = null, threshold = 0.9))
  }

  @Test fun gateConfirmsAtOrAboveThreshold() {
    assertEquals(WakeVerifyGate.Decision.Confirm, WakeVerifyGate.decide(0.901, 0.901))
    assertEquals(WakeVerifyGate.Decision.Confirm, WakeVerifyGate.decide(0.95, 0.901))
  }

  @Test fun gateRejectsBelowThreshold() {
    val d = WakeVerifyGate.decide(0.70, 0.901)
    assertTrue(d is WakeVerifyGate.Decision.Reject)
    d as WakeVerifyGate.Decision.Reject
    assertEquals(0.70, d.score, 1e-12)
    assertEquals(0.901, d.threshold, 1e-12)
  }
}
