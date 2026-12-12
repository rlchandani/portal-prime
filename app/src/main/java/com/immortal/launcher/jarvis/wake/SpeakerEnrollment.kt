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
 * The owner-specific speaker enrollment (`wake/speaker-enrollment.json`): side-loaded from
 * tools/wake/export_speaker_enrollment.py (the offline prototype), or written on this Portal by "Teach Jarvis your
 * voice" ([SpeakerProfileStore]). It is never bundled, committed, synced or shipped. Format v1 (all embeddings are rows of [dim] numbers; the scorer L2-normalises them again):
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
 *
 * On-device extension (written by "Teach Jarvis your voice", [encode]; same format and version): instead of the
 * top-level `enrollment`, a `profiles` array — one entry per household member — and the cohort by reference to the
 * bundled public asset:
 * ```
 *   "cohort_asset": "wake/speaker/cohort-v1.f32", "cohort_sha256": "<[COHORT_SHA256]>",
 *   "profiles": [{ "id": "...", "name": "...", "adopted": n,
 *                  "explicit": [[...] x 15], "implicit": [[...] x 3k],     // raw embeddings only, never audio
 *                  "enrollment_cohort_mean": m, "enrollment_cohort_std": s }, ...]
 * ```
 * A legacy single-owner file parses ([parseProfiles]) into one profile with id [SIDELOADED_ID], scored exactly as
 * before. Older builds reject the extended file (no `enrollment` key) and so fall back to no speaker check.
 */
internal object SpeakerEnrollment {
  const val FORMAT = "hearthpane.speaker-enrollment"
  const val VERSION = 1
  const val FILE = "speaker-enrollment.json"
  const val MODEL_ASSET = "wake/speaker/wespeaker_en_voxceleb_resnet34.onnx"
  /** SHA-256 of [MODEL_ASSET] (WeSpeaker ResNet34 VoxCeleb, the file the prototype was evaluated with). */
  const val MODEL_SHA256 = "6928c40c3b5c695352998c261cb6f2250c4e52a991e324c0f63c2e10fe7c31f8"
  /** The AS-norm cohort, bundled: the prototype's exact 958 LibriSpeech + DiPCo embeddings (raw float32 LE, 256/row). */
  const val COHORT_ASSET = "wake/speaker/cohort-v1.f32"
  const val COHORT_SHA256 = "902c1e0c69beb4b0c6072d9189dc1e7cc5f88efff254b940fef6c7c185a3c011"
  /** Enrollment-padding background: 10 x 1.5 s of public DiPCo U02 eval audio, int16 LE (tools/wake/build_speaker_assets.py). */
  const val NOISE_ASSET = "wake/speaker/noise-v1.pcm"
  const val NOISE_SHA256 = "92682cce3fc98edda1bf96e30d2170899a374c61157c4e0ee1ec33bac6be8a1b"
  /** The id a legacy side-loaded single-owner enrollment gets as a profile. */
  const val SIDELOADED_ID = "sideloaded"
  /** The frozen PREREG speaker_check threshold (stage3 w15 k5_asnorm_aug far10@90); on-device enrollments use it. */
  const val PREREG_THRESHOLD = 2.78695806971271
  private const val STATS_TOLERANCE = 1e-6
  private const val SELFTEST_TOLERANCE = 1e-5

  /** A legacy single-owner document (top-level `enrollment` + inline `cohort`) as its scorer. */
  fun parse(json: String): Result<SpeakerScorer> = runCatching { parseLegacy(JSONObject(json)) }

  /**
   * Any document as [SpeakerProfiles]: the on-device `profiles` form (cohort from [bundledCohort], unit rows of
   * [COHORT_ASSET]), or a legacy file as one [SIDELOADED_ID] profile over its own inline cohort.
   */
  fun parseProfiles(json: String, bundledCohort: () -> List<DoubleArray>): Result<SpeakerProfiles> = runCatching {
    val root = JSONObject(json)
    if (!root.has("profiles")) {
      val legacy = parseLegacy(root)
      val raw = rawRows(root.getJSONArray("enrollment"), legacy.dim, "enrollment")
      return@runCatching SpeakerProfiles(legacy.cohort, legacy.threshold, legacy.topN,
          listOf(SpeakerProfile(SIDELOADED_ID, "", raw)))
    }
    val (dim, topN) = header(root)
    require(!root.has("enrollment")) { "profiles and a top-level enrollment are exclusive" }
    require(root.optString("cohort_asset") == COHORT_ASSET && root.optString("cohort_sha256") == COHORT_SHA256) {
      "cohort is not the bundled $COHORT_ASSET"
    }
    val cohort = bundledCohort()
    require(cohort.isNotEmpty() && cohort.all { it.size == dim }) { "bundled cohort dim mismatch (expected $dim)" }
    val arr = root.getJSONArray("profiles")
    val people = List(arr.length()) { i -> profile(arr.getJSONObject(i), dim, "profiles[$i]") }
    val profiles = SpeakerProfiles(cohort, root.getDouble("threshold"), topN, people)
    profiles.scorers.forEachIndexed { i, sc -> checkStats(arr.getJSONObject(i), sc, "profiles[$i]") }
    profiles
  }

  /** The on-device document for [profiles] (cohort by reference). Raw rows are written as exact doubles. */
  fun encode(profiles: SpeakerProfiles): String {
    val people = JSONArray()
    profiles.people.forEachIndexed { i, p ->
      val stats = profiles.scorers[i].enrollmentStats
      people.put(JSONObject().put("id", p.id).put("name", p.name).put("adopted", p.adopted)
          .put("explicit", rowsJson(p.explicit)).put("implicit", rowsJson(p.implicit))
          .put("enrollment_cohort_mean", stats.mean).put("enrollment_cohort_std", stats.std))
    }
    return JSONObject()
        .put("format", FORMAT).put("version", VERSION).put("model_sha256", MODEL_SHA256)
        .put("dim", profiles.dim).put("top_n", profiles.topN).put("threshold", profiles.threshold)
        .put("sample_rate", 16_000).put("window_s", 1.5)
        .put("cohort_asset", COHORT_ASSET).put("cohort_sha256", COHORT_SHA256)
        .put("profiles", people)
        .put("provenance", JSONObject().put("source", "on-device").put("enrollment", "5 takes x clean+snr10+far10")
            .put("implicit_margin", SpeakerProfiles.IMPLICIT_MARGIN).put("implicit_cap", SpeakerProfiles.IMPLICIT_CAP))
        .toString()
  }

  private fun header(root: JSONObject): Pair<Int, Int> {
    require(root.optString("format") == FORMAT) { "format is not $FORMAT" }
    require(root.optInt("version", -1) == VERSION) { "unsupported version ${root.opt("version")}" }
    require(root.optString("model_sha256") == MODEL_SHA256) { "enrollment was made for another model" }
    val dim = root.getInt("dim")
    require(dim > 0) { "dim must be positive" }
    val topN = root.getInt("top_n")
    require(topN > 0) { "top_n must be positive" }
    require(root.getDouble("threshold").isFinite()) { "threshold must be finite" }
    return dim to topN
  }

  private fun profile(o: JSONObject, dim: Int, what: String): SpeakerProfile {
    val explicit = rawRows(o.getJSONArray("explicit"), dim, "$what.explicit")
    val implicitArr = o.getJSONArray("implicit")
    val implicit = if (implicitArr.length() == 0) emptyList() else rawRows(implicitArr, dim, "$what.implicit")
    return SpeakerProfile(o.getString("id"), o.optString("name"), explicit, implicit, o.optInt("adopted", 0))
  }

  private fun rowsJson(rows: List<DoubleArray>): JSONArray =
      JSONArray().also { out -> rows.forEach { r -> out.put(JSONArray().also { a -> r.forEach { a.put(it) } }) } }

  private fun parseLegacy(root: JSONObject): SpeakerScorer {
    val (dim, topN) = header(root)
    val enrollment = unitRows(root.getJSONArray("enrollment"), dim, "enrollment")
    val cohort = unitRows(root.getJSONArray("cohort"), dim, "cohort")
    val scorer = SpeakerScorer(enrollment, cohort, root.getDouble("threshold"), topN)
    checkStats(root, scorer, "enrollment")
    root.optJSONArray("selftest")?.let { checkSelftest(it, scorer, dim) }
    return scorer
  }

  private fun checkStats(root: JSONObject, scorer: SpeakerScorer, what: String) {
    val mean = root.getDouble("enrollment_cohort_mean")
    val std = root.getDouble("enrollment_cohort_std")
    require(abs(mean - scorer.enrollmentStats.mean) <= STATS_TOLERANCE &&
        abs(std - scorer.enrollmentStats.std) <= STATS_TOLERANCE) {
      "$what cohort stats do not match the vectors (file $mean/$std, computed " +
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

  private fun rawRows(rows: JSONArray, dim: Int, what: String): List<DoubleArray> {
    require(rows.length() > 0) { "$what is empty" }
    return List(rows.length()) { r ->
      row(rows.getJSONArray(r), dim, "$what[$r]").also { v ->
        runCatching { SpeakerScore.l2Normalize(v) }.getOrElse { throw IllegalArgumentException("$what[$r]: ${it.message}") }
      }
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
