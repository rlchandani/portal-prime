/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The personal-model manifest parses the ESPHome-style sidecar and rejects anything off the device frontend contract. */
class WakeModelManifestTest {
  /** A valid manifest as the training task writes it; tweak one field per test with [withMicro]/[with]. */
  private fun validJson(): JSONObject = JSONObject(
      """
      {
        "wake_word": "hey jarvis",
        "model": "owner.tflite",
        "sha256": "ABC123def",
        "micro": { "probability_cutoff": 0.70, "sliding_window_size": 5,
                   "feature_step_size": 10, "tensor_arena_size": 23456 },
        "gain_stage": "agc1",
        "input_shape": [1, 3, 40],
        "input_quantization": { "scale": 0.1019, "zero_point": -128 }
      }
      """.trimIndent(),
  )

  private fun JSONObject.with(key: String, value: Any): JSONObject = put(key, value)
  private fun JSONObject.withMicro(key: String, value: Any): JSONObject =
      put("micro", getJSONObject("micro").put(key, value))

  @Test fun parsesAValidManifest() {
    val m = WakeModelManifest.parse(validJson().toString())
    assertNotNull(m)
    m!!
    assertEquals("hey jarvis", m.wakeWord)
    assertEquals(0.70f, m.cutoff)
    assertEquals(5, m.window)
    assertEquals(WakeModelManifest.GAIN_STAGE_AGC1, m.gainStage)
    assertEquals(listOf(1, 3, 40), m.inputShape)
    assertEquals(3, m.stride)
    assertEquals(0.1019, m.scale, 1e-9)
    assertEquals(-128, m.zeroPoint)
    assertEquals("ABC123def", m.sha256)
  }

  @Test fun theScoreTemplateCarriesTheManifestsOwnCutoffAndWindow() {
    val score = WakeModelManifest.parse(validJson().toString())!!.score()
    assertEquals(5, score.window)
    assertEquals(0.70f, score.cutoff)
  }

  @Test fun rejectsMalformedJson() {
    assertNull(WakeModelManifest.parse("not json at all"))
    assertNull(WakeModelManifest.parse(""))
  }

  @Test fun rejectsAMissingField() {
    assertNull(WakeModelManifest.parse(validJson().apply { remove("sha256") }.toString()))
    assertNull(WakeModelManifest.parse(validJson().apply { remove("input_quantization") }.toString()))
  }

  @Test fun rejectsAFeatureStepThatIsNotTenMilliseconds() {
    assertNull(WakeModelManifest.parse(validJson().withMicro("feature_step_size", 20).toString()))
  }

  @Test fun rejectsAnInputShapeOffTheFrontendContract() {
    assertNull(WakeModelManifest.parse(validJson().with("input_shape", org.json.JSONArray(listOf(1, 3, 32))).toString()))
    assertNull(WakeModelManifest.parse(validJson().with("input_shape", org.json.JSONArray(listOf(1, 40))).toString()))
  }

  @Test fun rejectsAnUnknownGainStage() {
    assertNull(WakeModelManifest.parse(validJson().with("gain_stage", "loud").toString()))
  }

  @Test fun acceptsBothKnownGainStages() {
    assertNotNull(WakeModelManifest.parse(validJson().with("gain_stage", "agc1").toString()))
    assertNotNull(WakeModelManifest.parse(validJson().with("gain_stage", "fixed32").toString()))
  }

  @Test fun rejectsACutoffOutsideZeroToOne() {
    assertNull(WakeModelManifest.parse(validJson().withMicro("probability_cutoff", 0.0).toString()))
    assertNull(WakeModelManifest.parse(validJson().withMicro("probability_cutoff", 1.01).toString()))
    assertNotNull(WakeModelManifest.parse(validJson().withMicro("probability_cutoff", 1.0).toString()))
  }

  @Test fun rejectsAWindowBelowOneOrAboveTheCap() {
    assertNull(WakeModelManifest.parse(validJson().withMicro("sliding_window_size", 0).toString()))
    assertNull(WakeModelManifest.parse(
        validJson().withMicro("sliding_window_size", WakeModelManifest.MAX_WINDOW + 1).toString()))
    assertNotNull(WakeModelManifest.parse(validJson().withMicro("sliding_window_size", 1).toString()))
  }

  @Test fun rejectsANonPositiveScale() {
    assertNull(WakeModelManifest.parse(validJson().with("input_quantization",
        JSONObject().put("scale", 0.0).put("zero_point", -128)).toString()))
  }

  @Test fun rejectsABlankSha() {
    assertNull(WakeModelManifest.parse(validJson().with("sha256", "   ").toString()))
  }
}
