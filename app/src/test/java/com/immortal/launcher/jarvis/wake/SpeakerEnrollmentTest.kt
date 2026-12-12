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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The side-loaded speaker enrollment JSON ([SpeakerEnrollment], written by tools/wake/export_speaker_enrollment.py).
 * Documents are built from the synthetic score fixture, never from owner data.
 */
class SpeakerEnrollmentTest {
  private val fixture = JSONObject(javaClass.classLoader!!.getResource("wake/speaker-score-fixtures.json")!!.readText())

  /** A valid v1 enrollment document over the fixture's synthetic embeddings. */
  private fun validDoc(): JSONObject {
    val cases = fixture.getJSONArray("cases")
    val selftest = JSONArray()
    for (i in 0 until 2) {
      val c = cases.getJSONObject(i)
      selftest.put(JSONObject().put("embedding", c.getJSONArray("embedding")).put("score", c.getDouble("score")))
    }
    return JSONObject()
        .put("format", SpeakerEnrollment.FORMAT)
        .put("version", SpeakerEnrollment.VERSION)
        .put("model_sha256", SpeakerEnrollment.MODEL_SHA256)
        .put("dim", fixture.getJSONObject("meta").getInt("dim"))
        .put("top_n", fixture.getJSONObject("meta").getInt("top_n"))
        .put("threshold", fixture.getJSONObject("meta").getDouble("threshold"))
        .put("enrollment", fixture.getJSONArray("enrollment"))
        .put("cohort", fixture.getJSONArray("cohort"))
        .put("enrollment_cohort_mean", fixture.getDouble("enrollment_cohort_mean"))
        .put("enrollment_cohort_std", fixture.getDouble("enrollment_cohort_std"))
        .put("selftest", selftest)
  }

  private fun reject(doc: JSONObject, expectInMessage: String) {
    val r = SpeakerEnrollment.parse(doc.toString())
    assertTrue("expected rejection for $expectInMessage", r.isFailure)
    val msg = r.exceptionOrNull()!!.message.orEmpty()
    assertTrue("message '$msg' should mention '$expectInMessage'", msg.contains(expectInMessage))
  }

  @Test fun parsesAValidDocumentIntoAScorerThatReproducesThePrototype() {
    val scorer = SpeakerEnrollment.parse(validDoc().toString()).getOrThrow()
    assertEquals(15, scorer.enrollment.size)
    assertEquals(160, scorer.cohort.size)
    assertEquals(fixture.getJSONObject("meta").getDouble("threshold"), scorer.threshold, 0.0)
    val cases = fixture.getJSONArray("cases")
    for (i in 0 until cases.length()) {
      val c = cases.getJSONObject(i)
      val emb = c.getJSONArray("embedding").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
      assertEquals(c.getDouble("score"), scorer.score(emb), 1e-5)
    }
  }

  @Test fun rejectsWrongFormatOrVersion() {
    reject(validDoc().put("format", "something-else"), "format")
    reject(validDoc().put("version", 2), "version")
  }

  @Test fun rejectsAnEnrollmentMadeForAnotherModel() {
    reject(validDoc().put("model_sha256", "0".repeat(64)), "model")
  }

  @Test fun rejectsDimensionMismatches() {
    reject(validDoc().put("dim", 31), "dim")
    val doc = validDoc()
    doc.getJSONArray("cohort").put(JSONArray(listOf(1.0, 2.0)))
    reject(doc, "dim")
  }

  @Test fun rejectsEmptySetsAndBadNumbers() {
    reject(validDoc().put("enrollment", JSONArray()), "enrollment")
    reject(validDoc().put("cohort", JSONArray()), "cohort")
    reject(validDoc().put("top_n", 0), "top_n")
    val zero = validDoc()
    zero.getJSONArray("enrollment").put(0, JSONArray(List(32) { 0.0 }))
    reject(zero, "enrollment")
  }

  @Test fun rejectsCohortStatsThatDoNotMatchTheVectors() {
    reject(validDoc().put("enrollment_cohort_mean", fixture.getDouble("enrollment_cohort_mean") + 0.01), "cohort stats")
  }

  @Test fun rejectsAFailingSelfTest() {
    val doc = validDoc()
    doc.getJSONArray("selftest").getJSONObject(0).put("score", 0.0)
    reject(doc, "selftest")
  }

  @Test fun rejectsMalformedJson() {
    assertTrue(SpeakerEnrollment.parse("{not json").isFailure)
    assertTrue(SpeakerEnrollment.parse("{}").isFailure)
  }

  /**
   * Opt-in check of a REAL exported enrollment (owner data, never committed): set SPEAKER_ENROLLMENT_JSON to the
   * exporter's output path. Skipped otherwise.
   */
  @Test fun stagedEnrollmentParsesWhenProvided() {
    val path = System.getenv("SPEAKER_ENROLLMENT_JSON")
    assumeTrue("SPEAKER_ENROLLMENT_JSON not set", !path.isNullOrBlank())
    val scorer = SpeakerEnrollment.parse(File(path!!).readText()).getOrThrow()
    println("staged enrollment OK: ${scorer.enrollment.size} enrollment x ${scorer.dim}, cohort ${scorer.cohort.size}, " +
        "threshold ${scorer.threshold}, stats ${scorer.enrollmentStats}")
  }

  @Test fun bundledModelMatchesThePinnedHash() {
    val asset = listOf(File("src/main/assets/${SpeakerEnrollment.MODEL_ASSET}"),
        File("app/src/main/assets/${SpeakerEnrollment.MODEL_ASSET}")).first { it.isFile }
    val digest = MessageDigest.getInstance("SHA-256").digest(asset.readBytes())
    assertEquals(SpeakerEnrollment.MODEL_SHA256, digest.joinToString("") { "%02x".format(it) })
  }
}
