/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import java.io.File
import java.nio.FloatBuffer

/**
 * Stage 3 of "Hey Jarvis": is it the enrolled owner speaking? WeSpeaker ResNet34 (VoxCeleb, CC-BY-4.0, bundled at
 * [SpeakerEnrollment.MODEL_ASSET] with its NOTICE) embeds a window through the training-matched [SpeakerFbank];
 * [SpeakerScorer] compares it with the owner's side-loaded enrollment (mean cosine + AS-norm, prototype threshold).
 *
 * Exactly the prototype that was evaluated offline (wake-research stage3 + holdout, PREREG.json): the window is the
 * 1.5 s ([WINDOW_SAMPLES]) ending at the stage-1 score peak, 16 kHz samples in [-1, 1]. The enrollment
 * (`wake/speaker-enrollment.json`) is owner-specific and only ever side-loaded, checked internal-first like
 * [WakeVerifierStore]. Without one, [create] returns null and nothing changes. Not wired into the wake engine yet.
 * Not thread-safe: one instance per thread (fbank scratch); ORT inference ~19 ms per window on one desktop core.
 */
internal class SpeakerVerifier private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    val scorer: SpeakerScorer,
) {
  private val fbank = SpeakerFbank()
  private val inputName = session.inputNames.first()

  /** The raw (un-normalised) speaker embedding of [window]. */
  fun embed(window: FloatArray): FloatArray {
    val feats = fbank.compute(window)
    val shape = longArrayOf(1, feats.frames.toLong(), SpeakerFbank.NUM_BINS.toLong())
    OnnxTensor.createTensor(env, FloatBuffer.wrap(feats.data), shape).use { input ->
      session.run(mapOf(inputName to input)).use { out ->
        @Suppress("UNCHECKED_CAST")
        val embs = out.get(0).value as Array<FloatArray>
        return embs[0].copyOf()
      }
    }
  }

  /**
   * AS-normed speaker score of [window] (the 1.5 s ending at the stage-1 peak). Throws [IllegalArgumentException]
   * for a window shorter than one 25 ms frame.
   */
  fun score(window: FloatArray): Double = scorer.score(embed(window))

  /** True iff [window] scores at or above the enrollment's threshold. */
  fun accept(window: FloatArray): Boolean = score(window) >= scorer.threshold

  fun close() = session.close()

  companion object {
    private const val TAG = "HearthpaneWake"
    /** 1.5 s at 16 kHz: the prototype's window, ending at stage 1's peak. */
    const val WINDOW_SAMPLES = 24000

    /** The verifier, or null when no valid enrollment is staged or the model fails to load (logged). */
    fun create(context: Context): SpeakerVerifier? {
      val file = locate(context) ?: return null
      val scorer = runCatching { SpeakerEnrollment.parse(file.readText()).getOrThrow() }
          .onFailure { android.util.Log.w(TAG, "speaker enrollment rejected: ${it.message}") }
          .getOrNull() ?: return null
      return runCatching {
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1); setInterOpNumThreads(1) }
        val bytes = context.assets.open(SpeakerEnrollment.MODEL_ASSET).use { it.readBytes() }
        val session = env.createSession(bytes, opts)
        val outDim = (session.outputInfo.values.first().info as TensorInfo).shape.last()
        if (outDim != scorer.dim.toLong()) {
          session.close()
          error("model embedding dim $outDim != enrollment dim ${scorer.dim}")
        }
        SpeakerVerifier(env, session, scorer)
      }.onFailure { android.util.Log.w(TAG, "speaker model failed to load: ${it.message}") }.getOrNull()
    }

    /** The staged enrollment: `filesDir/wake/` first, then `getExternalFilesDir("wake")/`; null if none. */
    fun locate(context: Context): File? = buildList {
      add(File(context.filesDir, WakeModelStore.DIR))
      runCatching { context.getExternalFilesDir(WakeModelStore.DIR) }.getOrNull()?.let(::add)
    }.map { File(it, SpeakerEnrollment.FILE) }.firstOrNull { it.isFile }
  }
}
