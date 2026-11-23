/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure pick: a personal model is taken only when its manifest, gain stage and sha-256 all line up. */
class WakeModelSourceTest {
  private val sha = "a1b2c3d4e5f6"
  private val agc = WakeModelManifest.GAIN_STAGE_AGC1

  private fun manifestJson(gainStage: String = agc, sha256: String = sha) = """
      {
        "wake_word": "hey jarvis",
        "model": "owner.tflite",
        "sha256": "$sha256",
        "micro": { "probability_cutoff": 0.70, "sliding_window_size": 5,
                   "feature_step_size": 10, "tensor_arena_size": 23456 },
        "gain_stage": "$gainStage",
        "input_shape": [1, 3, 40],
        "input_quantization": { "scale": 0.1019, "zero_point": -128 }
      }
      """.trimIndent()

  @Test fun noSidecarManifestUsesTheBundledModelQuietly() {
    val source = WakeModelSource.choose(manifestJson = null, modelSha256 = sha, buildGainStage = agc)
    assertEquals(WakeModelSource.Bundled(null), source)
  }

  @Test fun aValidMatchingSidecarUsesThePersonalModel() {
    val source = WakeModelSource.choose(manifestJson(), modelSha256 = sha, buildGainStage = agc)
    assertTrue(source is WakeModelSource.Custom)
    assertEquals(0.70f, (source as WakeModelSource.Custom).manifest.cutoff)
  }

  @Test fun anInvalidManifestFallsBackWithAReason() {
    val source = WakeModelSource.choose("{ broken", modelSha256 = sha, buildGainStage = agc)
    assertTrue(source is WakeModelSource.Bundled)
    assertNotNull((source as WakeModelSource.Bundled).reason)
  }

  @Test fun aGainStageTrainedForAnotherBuildFallsBack() {
    val source = WakeModelSource.choose(
        manifestJson(gainStage = WakeModelManifest.GAIN_STAGE_FIXED32), modelSha256 = sha, buildGainStage = agc)
    assertTrue(source is WakeModelSource.Bundled)
    assertNotNull((source as WakeModelSource.Bundled).reason)
  }

  @Test fun aMissingModelFileFallsBack() {
    val source = WakeModelSource.choose(manifestJson(), modelSha256 = null, buildGainStage = agc)
    assertTrue(source is WakeModelSource.Bundled)
  }

  @Test fun aShaMismatchFallsBack() {
    val source = WakeModelSource.choose(manifestJson(), modelSha256 = "deadbeef", buildGainStage = agc)
    assertTrue(source is WakeModelSource.Bundled)
    assertNotNull((source as WakeModelSource.Bundled).reason)
  }

  @Test fun shaMatchingIsCaseInsensitive() {
    val source = WakeModelSource.choose(manifestJson(sha256 = sha.uppercase()), modelSha256 = sha, buildGainStage = agc)
    assertTrue(source is WakeModelSource.Custom)
  }

  // --- pick(): choosing among the staged personal models for the selected wake word ---

  /** A validated [WakeModelSource.Custom] whose manifest names [word], for the pick() fallback-chain tests. */
  private fun custom(word: String): WakeModelSource.Custom =
      WakeModelSource.choose(manifestJson().replaceFirst("hey jarvis", word), modelSha256 = sha, buildGainStage = agc)
          .let { it as WakeModelSource.Custom }

  @Test fun pickWithNothingStagedUsesTheBundledModelQuietly() {
    assertEquals(WakeModelSource.Bundled(null), WakeModelSource.pick(WakeWord.JARVIS, emptyList()))
  }

  @Test fun pickTakesTheStagedModelMatchingTheSelectedWord() {
    val staged = listOf(custom("hey jarvis"), custom("jarvis"))
    val source = WakeModelSource.pick(WakeWord.JARVIS, staged)
    assertTrue(source is WakeModelSource.Custom)
    assertEquals("jarvis", (source as WakeModelSource.Custom).manifest.wakeWord)
  }

  @Test fun pickFallsBackToTheOtherStagedModelWhenTheSelectedWordIsNotStaged() {
    // Owner selected "Jarvis" but has only staged the "Hey Jarvis" personal model: use it rather than regress.
    val source = WakeModelSource.pick(WakeWord.JARVIS, listOf(custom("hey jarvis")))
    assertTrue(source is WakeModelSource.Custom)
    assertEquals("hey jarvis", (source as WakeModelSource.Custom).manifest.wakeWord)
  }
}
