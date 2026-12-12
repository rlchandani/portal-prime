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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * The stage-3 speaker-check scoring ([SpeakerScore], [SpeakerScorer]): L2 normalisation, cosine, mean score over the
 * padded enrollment, AS-norm with top-N cohort stats, threshold decision. Hand-computed synthetic cases plus a
 * golden fixture (`wake/speaker-score-fixtures.json`) whose expected values come from the prototype's own scoring
 * code (holdout/scripts/spk.py, reproduced verbatim in tools/wake/speaker_fixtures.py) on seeded random embeddings.
 */
class SpeakerScoreTest {
  @Test fun l2NormalizeGivesUnitLengthAndKeepsDirection() {
    val n = SpeakerScore.l2Normalize(floatArrayOf(3f, 4f))
    assertEquals(0.6, n[0], 1e-12)
    assertEquals(0.8, n[1], 1e-12)
  }

  @Test fun l2NormalizeRejectsZeroAndNonFiniteVectors() {
    assertThrows(IllegalArgumentException::class.java) { SpeakerScore.l2Normalize(floatArrayOf(0f, 0f)) }
    assertThrows(IllegalArgumentException::class.java) { SpeakerScore.l2Normalize(floatArrayOf(1f, Float.NaN)) }
  }

  @Test fun cosineIsScaleInvariant() {
    assertEquals(1.0, SpeakerScore.cosine(doubleArrayOf(1.0, 2.0), doubleArrayOf(10.0, 20.0)), 1e-12)
    assertEquals(0.0, SpeakerScore.cosine(doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0, 5.0)), 1e-12)
    assertEquals(-1.0, SpeakerScore.cosine(doubleArrayOf(1.0, 1.0), doubleArrayOf(-2.0, -2.0)), 1e-12)
  }

  @Test fun meanScoreAveragesCosineOverEveryPaddedEnrollmentCopy() {
    val probe = doubleArrayOf(1.0, 0.0)
    val enrollment = listOf(doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0, 1.0), doubleArrayOf(-1.0, 0.0))
    assertEquals((1.0 + 0.0 - 1.0) / 3.0, SpeakerScore.meanScore(probe, enrollment), 1e-12)
  }

  @Test fun cohortStatsUseTheTopNPopulationStdPlusEpsilon() {
    val scores = doubleArrayOf(0.1, 0.9, 0.5, 0.3, 0.7)
    val s = SpeakerScore.cohortStats(scores, topN = 3)
    // top 3 = 0.5, 0.7, 0.9 -> mean 0.7, population std sqrt(0.08/3)
    assertEquals(0.7, s.mean, 1e-12)
    assertEquals(sqrt(0.08 / 3.0) + 1e-9, s.std, 1e-12)
  }

  @Test fun cohortStatsTakeAllWhenFewerThanTopNLikeNumpy() {
    val s = SpeakerScore.cohortStats(doubleArrayOf(0.2, 0.4), topN = 100)
    assertEquals(0.3, s.mean, 1e-12)
    assertEquals(0.1 + 1e-9, s.std, 1e-12)
  }

  @Test fun cohortStatsDoNotReorderTheInput() {
    val scores = doubleArrayOf(0.3, 0.1, 0.2)
    SpeakerScore.cohortStats(scores, topN = 2)
    assertTrue(scores.contentEquals(doubleArrayOf(0.3, 0.1, 0.2)))
  }

  @Test fun asNormAveragesBothSidesZNorms() {
    val e = SpeakerScore.CohortStats(mean = 0.1, std = 0.05)
    val t = SpeakerScore.CohortStats(mean = 0.2, std = 0.1)
    assertEquals(0.5 * ((0.5 - 0.1) / 0.05 + (0.5 - 0.2) / 0.1), SpeakerScore.asNorm(0.5, e, t), 1e-12)
  }

  @Test fun acceptsAtOrAboveTheThresholdOnly() {
    val scorer = SpeakerScorer(
        enrollment = listOf(doubleArrayOf(1.0, 0.0, 0.0)),
        cohort = listOf(doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.6, 0.8)),
        threshold = 1.0, topN = 2)
    val s = scorer.score(floatArrayOf(1f, 0.1f, 0f))
    assertEquals(s >= 1.0, scorer.accept(floatArrayOf(1f, 0.1f, 0f)))
    val atThreshold = SpeakerScorer(scorer.enrollment, scorer.cohort, threshold = s, topN = 2)
    assertTrue(atThreshold.accept(floatArrayOf(1f, 0.1f, 0f)))
    val above = SpeakerScorer(scorer.enrollment, scorer.cohort, threshold = Math.nextUp(s), topN = 2)
    assertFalse(above.accept(floatArrayOf(1f, 0.1f, 0f)))
  }

  @Test fun scorerRejectsInconsistentInputs() {
    assertThrows(IllegalArgumentException::class.java) {
      SpeakerScorer(emptyList(), listOf(doubleArrayOf(1.0)), threshold = 0.0)
    }
    assertThrows(IllegalArgumentException::class.java) {
      SpeakerScorer(listOf(doubleArrayOf(1.0, 0.0)), emptyList(), threshold = 0.0)
    }
    assertThrows(IllegalArgumentException::class.java) {
      SpeakerScorer(listOf(doubleArrayOf(1.0, 0.0)), listOf(doubleArrayOf(1.0)), threshold = 0.0)
    }
    val ok = SpeakerScorer(listOf(doubleArrayOf(1.0, 0.0)), listOf(doubleArrayOf(0.0, 1.0)), threshold = 0.0)
    assertThrows(IllegalArgumentException::class.java) { ok.score(floatArrayOf(1f, 0f, 0f)) }
  }

  @Test fun reproducesPrototypeScoresOnSyntheticEmbeddings() {
    val doc = JSONObject(javaClass.classLoader!!.getResource("wake/speaker-score-fixtures.json")!!.readText())
    val meta = doc.getJSONObject("meta")
    val scorer = SpeakerScorer(
        enrollment = rows(doc.getJSONArray("enrollment")).map { SpeakerScore.l2Normalize(it) },
        cohort = rows(doc.getJSONArray("cohort")).map { SpeakerScore.l2Normalize(it) },
        threshold = meta.getDouble("threshold"),
        topN = meta.getInt("top_n"))
    assertEquals(doc.getDouble("enrollment_cohort_mean"), scorer.enrollmentStats.mean, 1e-12)
    assertEquals(doc.getDouble("enrollment_cohort_std"), scorer.enrollmentStats.std, 1e-12)
    val cases = doc.getJSONArray("cases")
    assertTrue(cases.length() in 3..5)
    var accepted = 0
    var maxErr = 0.0
    for (i in 0 until cases.length()) {
      val c = cases.getJSONObject(i)
      val emb = c.getJSONArray("embedding").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
      val probe = SpeakerScore.l2Normalize(c.getJSONArray("embedding").let { a -> DoubleArray(a.length()) { a.getDouble(it) } })
      assertEquals(c.getDouble("raw_mean_cosine"), SpeakerScore.meanScore(probe, scorer.enrollment), 1e-12)
      val t = SpeakerScore.cohortStats(DoubleArray(scorer.cohort.size) { SpeakerScore.dot(probe, scorer.cohort[it]) }, scorer.topN)
      assertEquals(c.getDouble("test_cohort_mean"), t.mean, 1e-12)
      assertEquals(c.getDouble("test_cohort_std"), t.std, 1e-12)
      assertEquals(c.getDouble("score"), scorer.scoreNormalized(probe), 1e-9)
      // the FloatArray (model output) path only loses float32 rounding of the probe
      val err = kotlin.math.abs(c.getDouble("score") - scorer.score(emb))
      maxErr = maxOf(maxErr, err)
      assertTrue("${c.getString("name")} float path err=$err", err <= 1e-5)
      assertEquals(c.getString("name"), c.getBoolean("accept"), scorer.accept(emb))
      if (c.getBoolean("accept")) accepted++
    }
    assertTrue("fixture must straddle the threshold", accepted in 1 until cases.length())
    println("speaker score parity OK: float-path maxErr=$maxErr")
  }

  private fun rows(a: JSONArray): List<DoubleArray> = List(a.length()) { r ->
    a.getJSONArray(r).let { row -> DoubleArray(row.length()) { row.getDouble(it) } }
  }
}
