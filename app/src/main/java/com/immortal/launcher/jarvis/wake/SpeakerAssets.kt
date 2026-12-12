/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * The two public-data assets on-device enrollment needs (built by tools/wake/build_speaker_assets.py; licences in
 * assets/wake/speaker/NOTICE): the AS-norm cohort ([SpeakerEnrollment.COHORT_ASSET], embeddings of LibriSpeech CC BY
 * 4.0 and DiPCo CDLA-Permissive-1.0 speech — the prototype's exact cohort) and the padding background
 * ([SpeakerEnrollment.NOISE_ASSET], DiPCo U02 eval audio). Both are SHA-256 pinned; a mismatch fails loudly. Loaded
 * once per process and kept (unit cohort ≈ 2 MB of doubles).
 */
internal object SpeakerAssets {
  const val DIM = 256
  const val NOISE_WINDOWS = 10

  @Volatile private var cohortCache: List<DoubleArray>? = null

  /** The cohort as unit rows (throws if the asset is missing or not the pinned file). */
  fun cohort(context: Context): List<DoubleArray> = cohortCache ?: synchronized(this) {
    cohortCache ?: decodeCohort(read(context, SpeakerEnrollment.COHORT_ASSET, SpeakerEnrollment.COHORT_SHA256))
        .also { cohortCache = it }
  }

  /** The [NOISE_WINDOWS] padding windows, samples in [-1, 1] (fresh arrays). */
  fun noise(context: Context): List<FloatArray> =
      decodeNoise(read(context, SpeakerEnrollment.NOISE_ASSET, SpeakerEnrollment.NOISE_SHA256))

  /** Raw float32 LE rows of [DIM], L2-normalised. Pure. */
  fun decodeCohort(bytes: ByteArray): List<DoubleArray> {
    require(bytes.size % (4 * DIM) == 0 && bytes.isNotEmpty()) { "cohort asset size ${bytes.size} is not whole rows" }
    val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    return List(bytes.size / (4 * DIM)) { r -> SpeakerScore.l2Normalize(FloatArray(DIM) { b.get(r * DIM + it) }) }
  }

  /** int16 LE PCM as [NOISE_WINDOWS] windows of [SpeakerVerifier.WINDOW_SAMPLES]. Pure. */
  fun decodeNoise(bytes: ByteArray): List<FloatArray> {
    val n = SpeakerVerifier.WINDOW_SAMPLES
    require(bytes.size == NOISE_WINDOWS * n * 2) { "noise asset size ${bytes.size} != ${NOISE_WINDOWS * n * 2}" }
    val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return List(NOISE_WINDOWS) { w -> FloatArray(n) { b.get(w * n + it) / 32768f } }
  }

  private fun read(context: Context, asset: String, sha256: String): ByteArray {
    val bytes = context.assets.open(asset).use { it.readBytes() }
    val got = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    check(got == sha256) { "$asset is not the pinned file" }
    return bytes
  }
}
