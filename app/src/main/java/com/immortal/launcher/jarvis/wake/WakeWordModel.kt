/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs

/**
 * A microWakeWord streaming model on TensorFlow Lite — the bundled `hey_jarvis` asset, or the owner's side-loaded
 * personal model when one is staged and valid (see [WakeModelStore]). The model keeps its own audio context in
 * resource variables, so it takes only the newest 30 ms of features per call; [push] buffers frontend frames and runs
 * it once every [WakeFeatures.stride] frames. One thread, single-threaded interpreter (a ~50 KB int8 model: well under
 * a millisecond per call). Not thread-safe; [load] never throws.
 *
 * [scoreTemplate] is the [WakeScore] the active model is calibrated for: this build's default for the bundled model,
 * or the personal model's own cutoff/window from its manifest. The capture loop seeds each session from it.
 */
internal class WakeWordModel private constructor(
    private val mapped: MappedByteBuffer,
    private var interpreter: Interpreter,
    private val features: WakeFeatures,
    val scoreTemplate: WakeScore,
) : Closeable {
  private val input = ByteBuffer.allocateDirect(features.stride * CHANNELS).order(ByteOrder.nativeOrder())
  private val frame = ByteArray(features.stride * CHANNELS)
  private val output = ByteBuffer.allocateDirect(1).order(ByteOrder.nativeOrder())
  private var buffered = 0

  /** Add one 10 ms frame; returns the model's uint8 probability (0..255) when this frame completed an input. */
  fun push(frontendFrame: IntArray): Int? {
    features.quantize(frontendFrame, buffered, frame)
    if (++buffered < features.stride) return null
    buffered = 0
    input.rewind()
    input.put(frame)
    input.rewind()
    output.rewind()
    interpreter.run(input, output)
    return output.get(0).toInt() and BYTE
  }

  /**
   * Forget all audio context. The streaming state lives in resource variables an interpreter can't clear, so
   * this builds a fresh interpreter over the same mapped model (a few milliseconds, once per capture start).
   */
  fun reset() {
    buffered = 0
    runCatching { interpreter.close() }
    interpreter = newInterpreter(mapped)
  }

  override fun close() {
    runCatching { interpreter.close() }
  }

  companion object {
    private const val TAG = "HearthpaneWake"
    const val ASSET = "wake/hey_jarvis.tflite"

    /** The pre-gain this build runs ([WakeAgc]). A personal model trained through another stage is refused. */
    const val BUILD_GAIN_STAGE = WakeModelManifest.GAIN_STAGE_AGC1

    private const val CHANNELS = MicroFilterbank.CHANNELS
    private const val BYTE = 0xFF

    /** TFLite reports the input scale as a float; the manifest records more digits, so compare within this. */
    private const val SCALE_TOLERANCE = 1e-4

    /**
     * The active model for the [selected] wake word, or null (logged) when TFLite can't run here at all. Prefers the
     * owner's side-loaded personal model whose manifest matches [selected] when one is staged and every check passes,
     * then the other staged personal model, otherwise the bundled `hey_jarvis` asset. Never throws.
     */
    fun load(context: Context, selected: WakeWord): WakeWordModel? =
        loadCustom(context, selected) ?: loadBundled(context)

    /** The bundled `hey_jarvis` asset with this build's default [WakeScore]. Null when the TFLite runtime is absent. */
    private fun loadBundled(context: Context): WakeWordModel? = try {
      build(mapAsset(context), WakeScore())
    } catch (e: Throwable) {
      // UnsatisfiedLinkError (no native library) is an Error, not an Exception: still just "unavailable".
      Log.w(TAG, "wake model unavailable: ${e.javaClass.simpleName}")
      null
    }

    /**
     * The owner's personal model for [selected], or null to fall back to the bundled one: null when none is staged
     * (the quiet common case), or — logged once each — when a staged manifest is invalid, its gain stage or sha-256
     * disagrees, or its mapped tensor does not match the manifest it was validated against. Reads every staged word
     * (the chosen one first), validates each through [WakeModelSource.choose], and lets [WakeModelSource.pick] decide
     * which to load for [selected]. Never throws.
     */
    private fun loadCustom(context: Context, selected: WakeWord): WakeWordModel? = try {
      val staged = stagedModels(context, selected)
      when (val source = WakeModelSource.pick(selected, staged.map { it.source })) {
        is WakeModelSource.Bundled -> null
        is WakeModelSource.Custom -> {
          val files = staged.first { it.source == source }.files
          val model = build(mapFile(files.model), source.manifest.score(), source.manifest)
          Log.i(TAG, "loaded personal wake model '${source.manifest.wakeWord}' for selected '${selected.setting}' " +
              "(cutoff ${source.manifest.cutoff}, window ${source.manifest.window})")
          model
        }
      }
    } catch (e: Throwable) {
      Log.w(TAG, "personal wake model rejected (${e.message ?: e.javaClass.simpleName}); using bundled wake model")
      null
    }

    /** A staged stem's validated [source] paired with the [files] it came from. */
    private data class StagedModel(val files: WakeModelStore.Files, val source: WakeModelSource.Custom)

    /**
     * Every staged personal model, the [selected] word's file first so [WakeModelSource.pick] prefers it, then the
     * other word, then the legacy `custom.*` alias. Each is validated through [WakeModelSource.choose]; a rejected
     * stem is logged and dropped so only [WakeModelSource.Custom]s reach [WakeModelSource.pick].
     */
    private fun stagedModels(context: Context, selected: WakeWord): List<StagedModel> {
      // Probe the selected word first so pick() prefers it, then the other words, then the legacy alias last.
      val stems = (listOf(selected.stem) + WakeWord.entries.map { it.stem } + WakeModelStore.LEGACY_STEM).distinct()
      return WakeModelStore.locateAll(context, stems).mapNotNull { files ->
        when (val source = WakeModelSource.choose(
            WakeModelStore.readManifest(files), WakeModelStore.modelSha256(files), BUILD_GAIN_STAGE)) {
          is WakeModelSource.Bundled -> {
            source.reason?.let { Log.w(TAG, "$it (${files.model.name}); not using it") }
            null
          }
          is WakeModelSource.Custom -> StagedModel(files, source)
        }
      }
    }

    /**
     * Build an interpreter over [mapped] and wrap it. When [expect] is given (a personal model), the mapped input
     * tensor must match that manifest's shape, scale and zero-point, or this throws and the caller falls back.
     */
    private fun build(mapped: MappedByteBuffer, score: WakeScore, expect: WakeModelManifest? = null): WakeWordModel {
      val interpreter = newInterpreter(mapped)
      try {
        val tensor = interpreter.getInputTensor(0)
        val shape = tensor.shape()
        val q = tensor.quantizationParams()
        check(shape.size == 3 && shape[2] == CHANNELS) { "unexpected input shape ${shape.contentToString()}" }
        if (expect != null) {
          check(shape.toList() == expect.inputShape) {
            "tensor shape ${shape.contentToString()} does not match manifest ${expect.inputShape}"
          }
          check(abs(q.scale - expect.scale) <= SCALE_TOLERANCE) {
            "tensor scale ${q.scale} does not match manifest ${expect.scale}"
          }
          check(q.zeroPoint == expect.zeroPoint) {
            "tensor zero-point ${q.zeroPoint} does not match manifest ${expect.zeroPoint}"
          }
        }
        return WakeWordModel(mapped, interpreter, WakeFeatures(q.scale, q.zeroPoint, shape[1]), score)
      } catch (e: Throwable) {
        runCatching { interpreter.close() } // don't leak the native interpreter when a check fails
        throw e
      }
    }

    private fun newInterpreter(model: MappedByteBuffer): Interpreter =
        Interpreter(model, Interpreter.Options().setNumThreads(1))

    private fun mapAsset(context: Context): MappedByteBuffer = context.assets.openFd(ASSET).use { fd ->
      FileInputStream(fd.fileDescriptor).channel.use { channel ->
        channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
      }
    }

    private fun mapFile(file: File): MappedByteBuffer = FileInputStream(file).channel.use { channel ->
      channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length())
    }
  }
}
