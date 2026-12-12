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
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * [SpeakerAugment] against tools/wake/speaker_augment_fixtures.py (the Python mirror the acceptance test
 * check_ondevice_enrollment.py runs on the owner's takes): same RNG bits, same RIR, same padded copies. Also pins the
 * bundled public assets the padding and the cohort come from.
 */
class SpeakerAugmentTest {
  private val fx = JSONObject(javaClass.classLoader!!.getResource("wake/speaker-augment-fixtures.json")!!.readText())

  private fun asset(name: String): File =
      listOf(File("src/main/assets/$name"), File("app/src/main/assets/$name")).first { it.isFile }

  private fun sha256(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

  /** The fixture's integer-LCG signal, bit-identical to speaker_augment_fixtures.signal. */
  private fun signal(n: Int): FloatArray {
    var v = 12345L
    return FloatArray(n) { i ->
      v = (1103515245L * v + 12345L) % (1L shl 31)
      val amp = if ((i / 4000) % 2 == 0) 1.0 else 0.05
      (((v shr 8) % 2001 - 1000) / 4000.0 * amp).toFloat()
    }
  }

  private fun doubles(a: JSONArray) = DoubleArray(a.length()) { a.getDouble(it) }

  @Test fun splitMixMatchesThePythonBitsAndDistributions() {
    val rng = SpeakerAugment.Rng(SpeakerAugment.SEED)
    val hex = fx.getJSONArray("splitmix_u64_hex")
    for (i in 0 until hex.length()) assertEquals(java.lang.Long.parseUnsignedLong(hex.getString(i), 16), rng.nextLong())
    val r2 = SpeakerAugment.Rng(SpeakerAugment.SEED)
    doubles(fx.getJSONArray("uniforms_after_reset")).forEach { assertEquals(it, r2.uniform(), 0.0) }
    doubles(fx.getJSONArray("normals_after_4_uniforms")).forEach { assertEquals(it, r2.normal(), 1e-12) }
  }

  @Test fun rirMatchesThePrototypeRoomModel() {
    val h = SpeakerAugment.rir(SpeakerAugment.Rng(SpeakerAugment.SEED))
    val want = fx.getJSONObject("rir_seed0")
    assertEquals(want.getInt("n"), h.size)
    assertEquals(want.getDouble("sum"), h.sum(), 1e-9)
    assertEquals(want.getDouble("sumsq"), h.sumOf { it * it }, 1e-9)
    val from = want.getInt("slice_from")
    doubles(want.getJSONArray("slice")).forEachIndexed { i, v -> assertEquals(v, h[from + i], 1e-12) }
    assertEquals(1.0, h[0], 0.0)
  }

  @Test fun paddedCopiesMatchThePythonPipeline() {
    val noise = SpeakerAssets.decodeNoise(asset(SpeakerEnrollment.NOISE_ASSET).readBytes())
    val x = signal(fx.getJSONObject("meta").getInt("window"))
    assertEquals(fx.getDouble("active_rms_signal"), SpeakerAugment.activeRms(DoubleArray(x.size) { x[it].toDouble() }), 1e-12)
    val probes = fx.getJSONObject("meta").getJSONArray("probes").let { a -> IntArray(a.length()) { a.getInt(it) } }
    val cases = fx.getJSONArray("augment")
    for (c in 0 until cases.length()) {
      val case = cases.getJSONObject(c)
      val copies = SpeakerAugment.augment(x, case.getInt("slot"), noise)
      val want = case.getJSONArray("copies")
      assertEquals(want.length(), copies.size)
      for (k in copies.indices) {
        val w = want.getJSONObject(k)
        val got = copies[k]
        val tag = "slot ${case.getInt("slot")} copy $k"
        assertEquals(tag, w.getInt("n"), got.size)
        assertEquals(tag, w.getDouble("sum"), got.sumOf { it.toDouble() }, 1e-4)
        assertEquals(tag, w.getDouble("sumsq"), got.sumOf { it.toDouble() * it }, 1e-4)
        doubles(w.getJSONArray("probes")).forEachIndexed { i, v -> assertEquals("$tag @${probes[i]}", v, got[probes[i]].toDouble(), 1e-7) }
      }
    }
  }

  @Test fun copiesKeepTheWindowLengthAndStayWithinThePeakLimit() {
    val noise = SpeakerAssets.decodeNoise(asset(SpeakerEnrollment.NOISE_ASSET).readBytes())
    val short = signal(9_000)
    val copies = SpeakerAugment.augment(short, 2, noise)
    assertEquals(SpeakerAugment.COPIES, copies.size)
    copies.forEach { c -> assertEquals(short.size, c.size); assertTrue(c.all { kotlin.math.abs(it) <= 0.99f + 1e-6f }) }
    assertTrue(copies[0].contentEquals(short))
  }

  @Test fun theSlotAloneDecidesTheRoomAndTheBackground() {
    val noise = SpeakerAssets.decodeNoise(asset(SpeakerEnrollment.NOISE_ASSET).readBytes())
    val x = signal(SpeakerVerifier.WINDOW_SAMPLES)
    assertTrue(SpeakerAugment.augment(x, 3, noise)[2].contentEquals(SpeakerAugment.augment(x, 3, noise)[2]))
    assertTrue(!SpeakerAugment.augment(x, 3, noise)[2].contentEquals(SpeakerAugment.augment(x, 8, noise)[2]))
  }

  @Test fun bundledPublicAssetsAreThePinnedFiles() {
    assertEquals(SpeakerEnrollment.COHORT_SHA256, sha256(asset(SpeakerEnrollment.COHORT_ASSET)))
    assertEquals(SpeakerEnrollment.NOISE_SHA256, sha256(asset(SpeakerEnrollment.NOISE_ASSET)))
    val cohort = SpeakerAssets.decodeCohort(asset(SpeakerEnrollment.COHORT_ASSET).readBytes())
    assertEquals(958, cohort.size)
    cohort.forEach { r -> assertEquals(256, r.size); assertEquals(1.0, SpeakerScore.dot(r, r), 1e-12) }
    assertEquals(SpeakerAssets.NOISE_WINDOWS, SpeakerAssets.decodeNoise(asset(SpeakerEnrollment.NOISE_ASSET).readBytes()).size)
  }

  @Test(expected = IllegalArgumentException::class) fun rejectsATruncatedNoiseAsset() {
    SpeakerAssets.decodeNoise(ByteArray(100))
  }

  @Test(expected = IllegalArgumentException::class) fun rejectsACohortThatIsNotWholeRows() {
    SpeakerAssets.decodeCohort(ByteArray(4 * 256 + 4))
  }
}
