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
import android.os.SystemClock
import java.io.File
import java.nio.FloatBuffer

/**
 * The speaker-embedding model alone: WeSpeaker ResNet34 (VoxCeleb, CC-BY-4.0, bundled at
 * [SpeakerEnrollment.MODEL_ASSET] with its NOTICE) behind the training-matched [SpeakerFbank]. Used by the wake engine
 * (inside [SpeakerVerifier]) and by on-device enrollment. [embed] uses this instance's fbank scratch (one thread);
 * [embedWith] takes the caller's own [SpeakerFbank], and the ORT session itself may run on several threads at once.
 */
internal class SpeakerModel private constructor(private val env: OrtEnvironment, private val session: OrtSession) {
  private val fbank = SpeakerFbank()
  private val inputName = session.inputNames.first()
  val dim: Long = (session.outputInfo.values.first().info as TensorInfo).shape.last()

  /** The raw (un-normalised) speaker embedding of [window] (16 kHz samples in [-1, 1], >= one 25 ms frame). */
  fun embed(window: FloatArray): FloatArray = embedWith(fbank, window)

  fun embedWith(features: SpeakerFbank, window: FloatArray): FloatArray {
    val feats = features.compute(window)
    val shape = longArrayOf(1, feats.frames.toLong(), SpeakerFbank.NUM_BINS.toLong())
    OnnxTensor.createTensor(env, FloatBuffer.wrap(feats.data), shape).use { input ->
      session.run(mapOf(inputName to input)).use { out ->
        @Suppress("UNCHECKED_CAST")
        val embs = out.get(0).value as Array<FloatArray>
        return embs[0].copyOf()
      }
    }
  }

  fun close() = session.close()

  companion object {
    /**
     * Intra-op threads for one embedding. The check sits between "Hey Jarvis" and the tone: on one Portal core it took
     * ~550 ms live (2026-12-20). The same graph split over 4 of the 8 cores computes the same embedding (only float
     * summation order can differ, ~1e-6), so the validated decisions stand; parity is re-checked with fleet wake_replay.
     */
    const val THREADS = 4

    /** The model, or null if it fails to load (logged). */
    fun create(context: Context): SpeakerModel? = runCatching {
      val env = OrtEnvironment.getEnvironment()
      // No spin-waiting: the check runs a few times an hour, so pool threads must sleep between runs, not spin.
      val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(THREADS); setInterOpNumThreads(1)
        addConfigEntry("session.intra_op.allow_spinning", "0")
      }
      val bytes = context.assets.open(SpeakerEnrollment.MODEL_ASSET).use { it.readBytes() }
      SpeakerModel(env, env.createSession(bytes, opts))
    }.onFailure { android.util.Log.w("HearthpaneWake", "speaker model failed to load: ${it.message}") }.getOrNull()
  }
}

/**
 * Stage 3 of "Hey Jarvis": is it someone enrolled on this Portal speaking? [SpeakerModel] embeds the window and
 * [SpeakerProfiles] scores it against every enrolled person (mean cosine + AS-norm, PREREG threshold), taking the best
 * match. One person enrolled = exactly the prototype evaluated offline (wake-research stage3 + holdout, PREREG.json);
 * the window is the 1.5 s ([WINDOW_SAMPLES]) ending at the stage-1 score peak, 16 kHz samples in [-1, 1].
 *
 * The profiles (`wake/speaker-enrollment.json`, side-loaded or written by "Teach Jarvis your voice") are checked
 * internal-first like [WakeVerifierStore]. Without any, [create] returns null and nothing changes. [embed] / [match]
 * belong to the capture thread; [embedOffThread] serves the implicit-enrollment worker, and [profiles] may be swapped
 * from any thread. ORT inference ~19 ms per window on one desktop core; [create] warms it up once.
 */
internal class SpeakerVerifier(private val model: SpeakerModel, profiles: SpeakerProfiles) {
  init {
    require(model.dim == profiles.dim.toLong()) { "model embedding dim ${model.dim} != enrollment dim ${profiles.dim}" }
  }

  @Volatile var profiles: SpeakerProfiles = profiles
    set(value) {
      require(value.dim.toLong() == model.dim) { "profiles dim ${value.dim} != model dim ${model.dim}" }
      field = value
    }
  private val lock = Any()
  private var closed = false

  val threshold: Double get() = profiles.threshold

  /** The raw (un-normalised) speaker embedding of [window]. Capture thread. */
  fun embed(window: FloatArray): FloatArray = model.embed(window)

  /** The best-matching enrolled person for [window]; null only if every profile was forgotten meanwhile. */
  fun match(window: FloatArray): SpeakerMatch? = profiles.match(embed(window))

  /** The best person's AS-normed score of [window]. Throws [IllegalArgumentException] for a window under 25 ms. */
  fun score(window: FloatArray): Double = match(window)?.score ?: Double.NEGATIVE_INFINITY

  /** True iff [window] scores at or above the threshold for some enrolled person. */
  fun accept(window: FloatArray): Boolean = match(window)?.accepted == true

  /** [embed] from another thread (its own fbank scratch); null once [close]d. */
  fun embedOffThread(window: FloatArray): FloatArray? = synchronized(lock) {
    if (closed) null else model.embedWith(SpeakerFbank(), window)
  }

  fun close() = synchronized(lock) {
    if (!closed) { closed = true; model.close() }
  }

  companion object {
    private const val TAG = "HearthpaneWake"
    /** 1.5 s at 16 kHz: the prototype's window, ending at stage 1's peak. */
    const val WINDOW_SAMPLES = 24000

    /**
     * The verifier, or null when no valid enrollment is staged or the model fails to load (logged). Warm-up: one score
     * on a silent window, so the first real wake does not pay ORT's first-run cost (logged in ms).
     */
    fun create(context: Context): SpeakerVerifier? {
      val profiles = SpeakerProfileStore.load(context)?.takeIf { it.people.isNotEmpty() } ?: return null
      val model = SpeakerModel.create(context) ?: return null
      val verifier = runCatching { SpeakerVerifier(model, profiles) }
          .onFailure { model.close(); android.util.Log.w(TAG, "speaker check not built: ${it.message}") }
          .getOrNull() ?: return null
      val t0 = SystemClock.elapsedRealtime()
      val warm = runCatching { verifier.score(FloatArray(WINDOW_SAMPLES)) }
      android.util.Log.i(TAG, "stage 3 warm-up: ${SystemClock.elapsedRealtime() - t0} ms" +
          (warm.exceptionOrNull()?.let { " (${it.javaClass.simpleName})" } ?: "") +
          ", ${profiles.people.size} enrolled")
      return verifier
    }

    /** The staged enrollment: `filesDir/wake/` first, then `getExternalFilesDir("wake")/`; null if none. */
    fun locate(context: Context): File? = buildList {
      add(File(context.filesDir, WakeModelStore.DIR))
      runCatching { context.getExternalFilesDir(WakeModelStore.DIR) }.getOrNull()?.let(::add)
    }.map { File(it, SpeakerEnrollment.FILE) }.firstOrNull { it.isFile }
  }
}
