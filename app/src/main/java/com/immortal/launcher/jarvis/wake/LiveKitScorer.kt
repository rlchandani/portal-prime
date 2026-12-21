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
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * The livekit-wakeword "hey jarvis" detector (Apache-2.0, assets/wake/livekit/, NOTICE + LICENSE alongside): one stateful
 * ONNX graph, 80 ms per step. Inputs `chunk` (1×1280 float PCM in [-1, 1]) plus state tensors; outputs `score` plus
 * `<state>_out`. Ported from livekit.wakeword.model._Stream 2.1.4: state starts at zero and is warmed up on
 * [WARMUP_FRAMES] silent steps, as in training. Chosen by the 2026-12 offline bench (best recall at every matched
 * false-accept rate; scratch-tmp/wake-research/bench). Not thread-safe: one per capture thread.
 */
internal class LiveKitScorer private constructor(private val env: OrtEnvironment, private val session: OrtSession) {
  private val stateNames: List<String> = session.inputNames.filter { it != CHUNK }
  private var state: Map<String, OnnxTensor> = zeroState()
  private val warm: Map<String, OnnxTensor>

  init {
    repeat(WARMUP_FRAMES) { step(FloatArray(FRAME_SAMPLES)) }
    warm = state
  }

  /** One 80 ms step of [frame] (1280 samples in [-1, 1]); returns the score in [0, 1]. */
  fun step(frame: FloatArray): Float {
    val chunk = OnnxTensor.createTensor(env, FloatBuffer.wrap(frame), longArrayOf(1, FRAME_SAMPLES.toLong()))
    val inputs = HashMap<String, OnnxTensor>(state).apply { put(CHUNK, chunk) }
    session.run(inputs).use { out ->
      val score = (out.get(SCORE).get().value as FloatArray)[0]
      val next = HashMap<String, OnnxTensor>(stateNames.size)
      for (name in stateNames) next[name] = copyOf(out.get(name + OUT_SUFFIX).get() as OnnxTensor)
      if (state !== warm) state.values.forEach { it.close() }
      state = next
      chunk.close()
      return score
    }
  }

  /** Back to the warmed-up start state (after a fire), like the reference reset(). */
  fun reset() {
    if (state !== warm) state.values.forEach { it.close() }
    state = warm
  }

  fun close() {
    if (state !== warm) state.values.forEach { it.close() }
    warm.values.forEach { it.close() }
    session.close()
  }

  private fun zeroState(): Map<String, OnnxTensor> = stateNames.associateWith { name ->
    val info = session.inputInfo.getValue(name).info as TensorInfo
    val n = info.shape.fold(1L) { a, b -> a * b }.toInt()
    if (info.type == ai.onnxruntime.OnnxJavaType.INT64) OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(n)), info.shape)
    else OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(n)), info.shape)
  }

  /** Output tensors die with their OrtSession.Result; keep a copy as the next step's input. */
  private fun copyOf(t: OnnxTensor): OnnxTensor = when (val info = t.info) {
    is TensorInfo -> if (info.type == ai.onnxruntime.OnnxJavaType.INT64) {
      val b = t.longBuffer; val a = LongArray(b.remaining()); b.get(a); OnnxTensor.createTensor(env, LongBuffer.wrap(a), info.shape)
    } else {
      val b = t.floatBuffer; val a = FloatArray(b.remaining()); b.get(a); OnnxTensor.createTensor(env, FloatBuffer.wrap(a), info.shape)
    }
    else -> error("unexpected output")
  }

  companion object {
    const val ASSET = "wake/livekit/hey_jarvis.onnx"
    const val FRAME_SAMPLES = 1280
    const val WARMUP_FRAMES = 25
    private const val CHUNK = "chunk"
    private const val SCORE = "score"
    private const val OUT_SUFFIX = "_out"
    /** Bench/room operating point: 1 false accept in 49 h of this household's audio (2026-12-10). */
    const val DEFAULT_THRESHOLD = 0.75f
    /**
     * Stage 1 of the selected cascade, S9 (holdout/PREREG3.json, proof run 2026-12-14): 0.45 followed by the speaker
     * check. 0 false accepts over 75.27 h of fresh household audio (one-sided 95% ≤ 0.040/h) and the best simulated owner
     * recall (two tries: 97% quiet / 77% evening). S6 at 0.60 also passed but hears the owner less (83% / 62%).
     */
    const val S6_THRESHOLD = 0.45f

    /**
     * [xnnpack] adds ONNX Runtime's XNNPACK execution provider (single thread). Live listening costs ~34% of a core
     * on Family (2026-12-21); XNNPACK may cut that, but only once fleet wake_replay shows its scores match the CPU
     * provider within the 0.01-per-step parity gate. Until then only replays use it.
     */
    fun create(context: Context, xnnpack: Boolean = false): LiveKitScorer? = runCatching {
      val env = OrtEnvironment.getEnvironment()
      val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1); setInterOpNumThreads(1)
        if (xnnpack) addXnnpack(mapOf("intra_op_num_threads" to "1"))
      }
      val bytes = context.assets.open(ASSET).use { it.readBytes() }
      LiveKitScorer(env, env.createSession(bytes, opts))
    }.onFailure { android.util.Log.w("HearthpaneWake", "livekit model failed to load: ${it.message}") }.getOrNull()
  }
}
