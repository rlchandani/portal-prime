/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * The side-loaded, owner-specific speaker enrollment (`wake/speaker-enrollment.json`), written by
 * tools/wake/export_speaker_enrollment.py from the offline prototype. It is never bundled, committed, synced or
 * shipped. Format v1 (all embeddings are rows of [dim] numbers; the scorer L2-normalises them again):
 *
 * ```
 * { "format": "hearthpane.speaker-enrollment", "version": 1,
 *   "model_sha256": "<sha256 of the bundled ONNX model>",
 *   "dim": 256, "top_n": 100, "threshold": 2.787,
 *   "enrollment": [[...], ...],            // padded enrollment: each take as clean + snr10 + far10 copies
 *   "cohort": [[...], ...],                // AS-norm cohort (public-corpus speakers)
 *   "enrollment_cohort_mean": m, "enrollment_cohort_std": s,   // integrity check, recomputed on load
 *   "selftest": [{"embedding": [...], "score": x}, ...],       // optional: expected scores, checked on load
 *   ... informational keys (sample_rate, window_s, frontend, provenance) are ignored }
 * ```
 * Parsing is strict: any inconsistency rejects the whole file, so the caller can fall back to no speaker check.
 */
internal object SpeakerEnrollment {
  const val FORMAT = "hearthpane.speaker-enrollment"
  const val VERSION = 1
  const val FILE = "speaker-enrollment.json"
  const val MODEL_ASSET = "wake/speaker/wespeaker_en_voxceleb_resnet34.onnx"
  /** SHA-256 of [MODEL_ASSET] (WeSpeaker ResNet34 VoxCeleb, the file the prototype was evaluated with). */
  const val MODEL_SHA256 = "6928c40c3b5c695352998c261cb6f2250c4e52a991e324c0f63c2e10fe7c31f8"
  private const val STATS_TOLERANCE = 1e-6
  private const val SELFTEST_TOLERANCE = 1e-5

  fun parse(json: String): Result<SpeakerScorer> = runCatching {
    val root = JSONObject(json)
    require(root.optString("format") == FORMAT) { "format is not $FORMAT" }
    require(root.optInt("version", -1) == VERSION) { "unsupported version ${root.opt("version")}" }
    require(root.optString("model_sha256") == MODEL_SHA256) { "enrollment was made for another model" }
    val dim = root.getInt("dim")
    require(dim > 0) { "dim must be positive" }
    val topN = root.getInt("top_n")
    require(topN > 0) { "top_n must be positive" }
    val enrollment = unitRows(root.getJSONArray("enrollment"), dim, "enrollment")
    val cohort = unitRows(root.getJSONArray("cohort"), dim, "cohort")
    val scorer = SpeakerScorer(enrollment, cohort, root.getDouble("threshold"), topN)
    checkStats(root, scorer)
    root.optJSONArray("selftest")?.let { checkSelftest(it, scorer, dim) }
    scorer
  }

  private fun checkStats(root: JSONObject, scorer: SpeakerScorer) {
    val mean = root.getDouble("enrollment_cohort_mean")
    val std = root.getDouble("enrollment_cohort_std")
    require(abs(mean - scorer.enrollmentStats.mean) <= STATS_TOLERANCE &&
        abs(std - scorer.enrollmentStats.std) <= STATS_TOLERANCE) {
      "enrollment cohort stats do not match the vectors (file $mean/$std, computed " +
          "${scorer.enrollmentStats.mean}/${scorer.enrollmentStats.std})"
    }
  }

  private fun checkSelftest(cases: JSONArray, scorer: SpeakerScorer, dim: Int) {
    for (i in 0 until cases.length()) {
      val c = cases.getJSONObject(i)
      val probe = row(c.getJSONArray("embedding"), dim, "selftest[$i]")
      val expected = c.getDouble("score")
      val actual = scorer.scoreNormalized(SpeakerScore.l2Normalize(probe))
      require(abs(actual - expected) <= SELFTEST_TOLERANCE) { "selftest[$i] score $actual != expected $expected" }
    }
  }

  private fun unitRows(rows: JSONArray, dim: Int, what: String): List<DoubleArray> {
    require(rows.length() > 0) { "$what is empty" }
    return List(rows.length()) { r ->
      val v = row(rows.getJSONArray(r), dim, "$what[$r]")
      runCatching { SpeakerScore.l2Normalize(v) }.getOrElse { throw IllegalArgumentException("$what[$r]: ${it.message}") }
    }
  }

  private fun row(a: JSONArray, dim: Int, what: String): DoubleArray {
    require(a.length() == dim) { "$what has ${a.length()} values, dim is $dim" }
    return DoubleArray(dim) { a.getDouble(it) }
  }
}
