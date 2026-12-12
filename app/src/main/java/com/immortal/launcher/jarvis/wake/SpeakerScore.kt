/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import kotlin.math.sqrt

/**
 * The stage-3 speaker check's scoring maths, a double-precision port of the prototype (wake-research
 * holdout/scripts/spk.py `Verifier.score_emb` / `cohort_stats`, stage3/scripts/common.py `l2n`):
 *
 *  - every embedding is L2-normalised (the prototype's only embedding normalisation; no mean subtraction);
 *  - raw score = mean cosine of the probe against every (noise/reverb-padded) enrollment embedding;
 *  - AS-norm: `0.5 * ((s - mu_e) / sd_e + (s - mu_t) / sd_t)`, where each side's mean / population std (+1e-9) is
 *    taken over its [TOP_N] highest cohort scores: the enrollment side over the cohort's mean cosine to the
 *    enrollment set (fixed per enrollment), the test side over the probe's cosine to each cohort embedding;
 *  - accept iff score >= threshold.
 * Pure; golden parity: SpeakerScoreTest.
 */
internal object SpeakerScore {
  const val TOP_N = 100
  const val STD_EPS = 1e-9

  /** Mean and std of the top-N cohort scores. */
  data class CohortStats(val mean: Double, val std: Double)

  fun l2Normalize(v: FloatArray): DoubleArray = l2Normalize(DoubleArray(v.size) { v[it].toDouble() })

  /** A new unit-length copy of [v]; rejects zero-length or non-finite vectors (numpy would silently yield NaN). */
  fun l2Normalize(v: DoubleArray): DoubleArray {
    require(v.isNotEmpty()) { "empty embedding" }
    require(v.all { it.isFinite() }) { "non-finite embedding value" }
    val norm = sqrt(dot(v, v))
    require(norm > 0.0) { "zero-length embedding" }
    return DoubleArray(v.size) { v[it] / norm }
  }

  fun dot(a: DoubleArray, b: DoubleArray): Double {
    require(a.size == b.size) { "dimension mismatch: ${a.size} vs ${b.size}" }
    var acc = 0.0
    for (i in a.indices) acc += a[i] * b[i]
    return acc
  }

  fun cosine(a: DoubleArray, b: DoubleArray): Double = dot(l2Normalize(a), l2Normalize(b))

  /** Mean cosine of a unit [probe] against unit [enrollment] vectors (`(e @ En.T).mean()`). */
  fun meanScore(probe: DoubleArray, enrollment: List<DoubleArray>): Double {
    require(enrollment.isNotEmpty()) { "empty enrollment" }
    var acc = 0.0
    for (e in enrollment) acc += dot(probe, e)
    return acc / enrollment.size
  }

  /** `cohort_stats`: mean and population std (+[STD_EPS]) of the [topN] highest [scores] (all, if fewer). */
  fun cohortStats(scores: DoubleArray, topN: Int = TOP_N): CohortStats {
    require(scores.isNotEmpty()) { "empty cohort scores" }
    require(topN > 0) { "topN must be positive" }
    val sorted = scores.sortedArray()
    val top = sorted.copyOfRange(maxOf(0, sorted.size - topN), sorted.size)
    val mean = top.sum() / top.size
    var sq = 0.0
    for (s in top) sq += (s - mean) * (s - mean)
    return CohortStats(mean, sqrt(sq / top.size) + STD_EPS)
  }

  /** Enrollment-side stats: per cohort member, its mean cosine to the enrollment set; then [cohortStats]. */
  fun enrollmentStats(cohort: List<DoubleArray>, enrollment: List<DoubleArray>, topN: Int = TOP_N): CohortStats =
      cohortStats(DoubleArray(cohort.size) { meanScore(cohort[it], enrollment) }, topN)

  fun asNorm(raw: Double, enrollment: CohortStats, test: CohortStats): Double =
      0.5 * ((raw - enrollment.mean) / enrollment.std + (raw - test.mean) / test.std)
}

/**
 * One owner's enrolled speaker check: unit [enrollment] and [cohort] embeddings, the decision [threshold], and the
 * AS-norm top-N. Immutable; the enrollment-side cohort stats are computed once here.
 */
internal class SpeakerScorer(
    val enrollment: List<DoubleArray>,
    val cohort: List<DoubleArray>,
    val threshold: Double,
    val topN: Int = SpeakerScore.TOP_N,
) {
  val dim: Int

  init {
    require(enrollment.isNotEmpty()) { "enrollment is empty" }
    require(cohort.isNotEmpty()) { "cohort is empty" }
    require(threshold.isFinite()) { "threshold must be finite" }
    require(topN > 0) { "top_n must be positive" }
    dim = enrollment[0].size
    require(enrollment.all { it.size == dim }) { "enrollment dim mismatch" }
    require(cohort.all { it.size == dim }) { "cohort dim mismatch (expected $dim)" }
  }

  val enrollmentStats: SpeakerScore.CohortStats = SpeakerScore.enrollmentStats(cohort, enrollment, topN)

  /** AS-normed score of a raw model embedding (normalised here). */
  fun score(embedding: FloatArray): Double = scoreNormalized(SpeakerScore.l2Normalize(embedding))

  /** AS-normed score of an already unit-length [probe]. */
  fun scoreNormalized(probe: DoubleArray): Double {
    require(probe.size == dim) { "embedding dim ${probe.size} != enrollment dim $dim" }
    val raw = SpeakerScore.meanScore(probe, enrollment)
    val test = SpeakerScore.cohortStats(DoubleArray(cohort.size) { SpeakerScore.dot(probe, cohort[it]) }, topN)
    return SpeakerScore.asNorm(raw, enrollmentStats, test)
  }

  fun accept(embedding: FloatArray): Boolean = score(embedding) >= threshold
}
