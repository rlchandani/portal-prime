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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SpeakerProfiles] (several household members, best match, implicit adoption) and the on-device form of
 * [SpeakerEnrollment]. Built from the synthetic score fixture only (seeded vectors, never owner data). The key
 * guarantee: one enrolled person scores exactly as the validated single-owner [SpeakerScorer].
 */
class SpeakerProfilesTest {
  private val fx = JSONObject(javaClass.classLoader!!.getResource("wake/speaker-score-fixtures.json")!!.readText())
  private val threshold = fx.getJSONObject("meta").getDouble("threshold")
  private val topN = fx.getJSONObject("meta").getInt("top_n")

  private fun rows(a: JSONArray) = List(a.length()) { r -> a.getJSONArray(r).let { v -> DoubleArray(v.length()) { v.getDouble(it) } } }
  private val enrollment = rows(fx.getJSONArray("enrollment"))
  private val cohort = rows(fx.getJSONArray("cohort")).map { SpeakerScore.l2Normalize(it) }
  private val cases = List(fx.getJSONArray("cases").length()) { fx.getJSONArray("cases").getJSONObject(it) }
  private fun emb(i: Int) = cases[i].getJSONArray("embedding").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
  private fun emb64(i: Int) = emb(i).let { e -> DoubleArray(e.size) { e[it].toDouble() } }

  private fun household(vararg people: SpeakerProfile) = SpeakerProfiles(cohort, threshold, topN, people.toList())
  private val owner = SpeakerProfile("who:1", "Sam", enrollment)

  /** A second synthetic "person": the enrollment rows rotated, so they sit far from the owner's. */
  private val other = SpeakerProfile("who:2", "Alex", enrollment.map { r -> DoubleArray(r.size) { r[(it + 97) % r.size] } })

  @Test fun onePersonScoresExactlyLikeTheValidatedSingleOwnerScorer() {
    val single = SpeakerScorer(enrollment.map { SpeakerScore.l2Normalize(it) }, cohort, threshold, topN)
    val p = household(owner)
    for (i in cases.indices) {
      val m = p.match(emb(i))!!
      assertEquals(single.score(emb(i)), m.score, 0.0)
      assertEquals(cases[i].getDouble("score"), m.score, 1e-5)
      assertEquals("who:1", m.id)
      assertNull(m.runnerUp)
      assertEquals(single.accept(emb(i)), m.accepted)
    }
  }

  @Test fun scoringTakesTheBestMatchingPerson() {
    val p = household(other, owner)
    for (i in cases.indices) {
      val m = p.match(emb(i))!!
      val sOwner = household(owner).match(emb(i))!!.score
      val sOther = household(other).match(emb(i))!!.score
      assertEquals(maxOf(sOwner, sOther), m.score, 0.0)
      assertEquals(minOf(sOwner, sOther), m.runnerUp!!, 0.0)
      assertEquals(if (sOwner >= sOther) "who:1" else "who:2", m.id)
    }
  }

  @Test fun nobodyEnrolledMeansNoMatch() {
    assertNull(household().match(emb(0)))
  }

  @Test fun adoptionNeedsAClearMarginAndNoOtherPersonPassing() {
    val t = threshold
    assertTrue(SpeakerProfiles.adoptable(SpeakerMatch("a", t + 2.0, null, t)))
    assertFalse(SpeakerProfiles.adoptable(SpeakerMatch("a", t + 1.99, null, t)))
    assertFalse(SpeakerProfiles.adoptable(SpeakerMatch("a", t - 1, null, t)))
    assertTrue(SpeakerProfiles.adoptable(SpeakerMatch("a", t + 3, t - 0.01, t)))
    assertFalse(SpeakerProfiles.adoptable(SpeakerMatch("a", t + 3, t, t)))
  }

  @Test fun adoptAppendsOneWakeAndCapsAtFortyOldestOut() {
    var p = household(owner, other)
    repeat(SpeakerProfiles.IMPLICIT_CAP + 3) { n ->
      val tag = DoubleArray(cohort[0].size) { if (it == 0) 1.0 else 0.01 * (n + 1) }
      p = p.adopt("who:1", List(SpeakerAugment.COPIES) { tag })
    }
    val o = p.person("who:1")!!
    assertEquals(SpeakerProfiles.IMPLICIT_CAP, o.implicitWakes)
    assertEquals(SpeakerProfiles.IMPLICIT_CAP + 3, o.adopted)
    assertEquals(enrollment.size, o.explicit.size)
    // The three oldest wakes (n = 0, 1, 2) are gone: the first kept row is wake n = 3.
    assertEquals(0.01 * 4, o.implicit[0][1], 1e-12)
    assertEquals(0, p.person("who:2")!!.implicitWakes)
    assertEquals(SpeakerEnroll.TAKES + SpeakerProfiles.IMPLICIT_CAP + 3, p.nextSlot("who:1"))
  }

  @Test fun adoptingIntoAnUnknownPersonChangesNothing() {
    val p = household(owner)
    assertTrue(p.adopt("nobody", List(SpeakerAugment.COPIES) { enrollment[0] }) === p)
  }

  @Test(expected = IllegalArgumentException::class) fun aWakeIsAlwaysThreeRows() {
    household(owner).adopt("who:1", listOf(enrollment[0]))
  }

  @Test fun reEnrollingReplacesThePersonAndForgettingRemovesThem() {
    val p = household(owner, other).adopt("who:1", List(SpeakerAugment.COPIES) { enrollment[1] })
    val again = p.with(SpeakerProfile("who:1", "Sam", enrollment.take(3)))
    assertEquals(listOf("who:2", "who:1"), again.people.map { it.id })
    assertEquals(0, again.person("who:1")!!.implicitWakes)
    assertEquals(3, again.person("who:1")!!.explicit.size)
    assertEquals(listOf("who:2"), again.without("who:1").people.map { it.id })
  }

  @Test fun onDeviceDocumentRoundTripsExactly() {
    val p = household(owner, other).adopt("who:2", List(SpeakerAugment.COPIES) { emb64(it) })
    val json = SpeakerEnrollment.encode(p)
    val back = SpeakerEnrollment.parseProfiles(json) { cohort }.getOrThrow()
    assertEquals(p.people.map { it.id to it.name }, back.people.map { it.id to it.name })
    assertEquals(1, back.person("who:2")!!.implicitWakes)
    assertEquals(1, back.person("who:2")!!.adopted)
    for (i in cases.indices) assertEquals(p.match(emb(i))!!.score, back.match(emb(i))!!.score, 0.0)
    val root = JSONObject(json)
    assertFalse("cohort is referenced, not inlined", root.has("cohort"))
    assertEquals(SpeakerEnrollment.COHORT_ASSET, root.getString("cohort_asset"))
  }

  @Test fun onDeviceDocumentIsStrict() {
    val good = JSONObject(SpeakerEnrollment.encode(household(owner)))
    fun rejects(doc: JSONObject, why: String) {
      val r = SpeakerEnrollment.parseProfiles(doc.toString()) { cohort }
      assertTrue("expected rejection: $why", r.isFailure)
      assertTrue("${r.exceptionOrNull()?.message} should mention $why", r.exceptionOrNull()!!.message.orEmpty().contains(why))
    }
    rejects(JSONObject(good.toString()).put("cohort_sha256", "0".repeat(64)), "cohort")
    rejects(JSONObject(good.toString()).put("enrollment", JSONArray()), "exclusive")
    rejects(JSONObject(good.toString()).also { it.getJSONArray("profiles").getJSONObject(0).put("enrollment_cohort_mean", 9.0) }, "stats")
    rejects(JSONObject(good.toString()).also {
      it.getJSONArray("profiles").put(JSONObject(it.getJSONArray("profiles").getJSONObject(0).toString()))
    }, "duplicate")
    rejects(JSONObject(good.toString()).also {
      it.getJSONArray("profiles").getJSONObject(0).getJSONArray("implicit").put(JSONArray(enrollment[0].toList()))
    }, "whole wakes")
  }

  @Test fun aLegacySideLoadedFileBecomesOneProfileScoredAsBefore() {
    val legacy = JSONObject()
        .put("format", SpeakerEnrollment.FORMAT).put("version", SpeakerEnrollment.VERSION)
        .put("model_sha256", SpeakerEnrollment.MODEL_SHA256)
        .put("dim", fx.getJSONObject("meta").getInt("dim")).put("top_n", topN).put("threshold", threshold)
        .put("enrollment", fx.getJSONArray("enrollment")).put("cohort", fx.getJSONArray("cohort"))
        .put("enrollment_cohort_mean", fx.getDouble("enrollment_cohort_mean"))
        .put("enrollment_cohort_std", fx.getDouble("enrollment_cohort_std"))
    val single = SpeakerEnrollment.parse(legacy.toString()).getOrThrow()
    var asked = false
    val p = SpeakerEnrollment.parseProfiles(legacy.toString()) { asked = true; cohort }.getOrThrow()
    assertFalse("a legacy file never needs the bundled cohort", asked)
    assertEquals(listOf(SpeakerEnrollment.SIDELOADED_ID), p.people.map { it.id })
    for (i in cases.indices) assertEquals(single.score(emb(i)), p.match(emb(i))!!.score, 0.0)
  }

  @Test fun profileInvariantsAreEnforced() {
    assertNotNull(runCatching { SpeakerProfile(" ", "", enrollment) }.exceptionOrNull())
    assertNotNull(runCatching { SpeakerProfile("a", "", emptyList()) }.exceptionOrNull())
    assertNotNull(runCatching { SpeakerProfile("a", "", enrollment, List(3) { enrollment[0] }, adopted = 0) }.exceptionOrNull())
    assertNotNull(runCatching { household(owner, owner) }.exceptionOrNull())
  }
}
