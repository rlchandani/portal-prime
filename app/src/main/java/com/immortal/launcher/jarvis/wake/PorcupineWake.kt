/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import ai.picovoice.porcupine.Porcupine
import ai.picovoice.porcupine.PorcupineException
import ai.picovoice.porcupine.PorcupineManager
import ai.picovoice.porcupine.PorcupineManagerCallback
import ai.picovoice.porcupine.PorcupineManagerErrorCallback
import android.content.Context
import android.os.SystemClock
import android.util.Log

/**
 * The production-grade "Hey Jarvis" wake engine: Picovoice Porcupine's built-in `JARVIS` keyword
 * ([Porcupine.BuiltInKeyword.JARVIS]). A drop-in alternative to the custom microWakeWord [WakeMic]
 * that emits the SAME wake signal ([Listener.onWake] with an uptime timestamp and a score), so it
 * can plug into [HearthpaneWake]'s existing path without changing how a wake opens Jarvis.
 *
 * INERT until the owner provides an AccessKey: [create] returns null when none is configured
 * ([PorcupineWakeConfig]). Nothing in the app wires this in yet — it is staged behind the default-OFF
 * flag; see `scratch-tmp/porcupine-integration-plan.md` for the swap plan and the remaining steps.
 *
 * NOTE: Porcupine owns its own [android.media.AudioRecord] internally. Unlike [WakeMic] it does NOT
 * expose the raw PCM, so the zero-gap handoff buffer ([WakeMic.Nogap] / NogapHandoff) cannot be fed
 * from here — Jarvis would open and listen live instead of replaying the spoken command. That
 * tradeoff is called out in the integration plan.
 */
internal class PorcupineWake private constructor(
    private val manager: PorcupineManager,
    private val listener: Listener,
) {
  /** The wake signal, shaped like [WakeMic.Events] so [HearthpaneWake] can consume either engine. */
  interface Listener {
    /** A wake was heard at [uptimeMs] ([SystemClock.uptimeMillis]) with [score] in [0, 1]. */
    fun onWake(uptimeMs: Long, score: Float)

    /** The engine stopped unexpectedly ([reason] is for the log, no audio). */
    fun onEnded(reason: String)
  }

  @Volatile private var started = false

  /** Start listening. Idempotent; a failure is logged and surfaced as [Listener.onEnded]. */
  fun start() {
    if (started) return
    runCatching { manager.start() }
        .onSuccess { started = true; Log.i(TAG, "listening (Porcupine, built-in JARVIS)") }
        .onFailure {
          Log.w(TAG, "could not start: ${it.javaClass.simpleName}")
          listener.onEnded("start failed")
        }
  }

  /** Stop listening and release the mic. Idempotent. */
  fun stop() {
    if (!started) return
    started = false
    runCatching { manager.stop() }.onFailure { Log.w(TAG, "stop failed: ${it.javaClass.simpleName}") }
  }

  /** Stop and free the native engine. The instance is unusable afterwards. */
  fun delete() {
    stop()
    runCatching { manager.delete() }
  }

  companion object {
    private const val TAG = "PorcupineWake"

    // Porcupine's callback reports only a keyword index, never a per-detection confidence. The shared
    // wake path carries a score (used for across-Portal arbitration and the log), so report a definite
    // maximal value: a Porcupine fire has already passed its own internal threshold.
    private const val DETECTION_SCORE = 1.0f

    /**
     * Build the engine for the built-in `JARVIS` keyword, or null when it cannot run: no AccessKey
     * configured ([PorcupineWakeConfig]) — the state until the owner provides one — or Porcupine
     * rejecting the key/model at init. A null return means "fall back to the bundled detector"; it
     * never throws. [sensitivity] is clamped to Porcupine's [0, 1] range.
     */
    fun create(context: Context, sensitivity: Float, listener: Listener): PorcupineWake? {
      val key = PorcupineWakeConfig.accessKey()
      if (key.isBlank()) {
        Log.i(TAG, "no AccessKey configured; Porcupine engine inert, using bundled detector")
        return null
      }
      val onKeyword = PorcupineManagerCallback { _ ->
        listener.onWake(SystemClock.uptimeMillis(), DETECTION_SCORE)
      }
      val onError = PorcupineManagerErrorCallback { error ->
        Log.w(TAG, "runtime error: ${error.message ?: error.javaClass.simpleName}")
        listener.onEnded("porcupine error")
      }
      return try {
        val manager = PorcupineManager.Builder()
            .setAccessKey(key)
            .setKeyword(Porcupine.BuiltInKeyword.JARVIS)
            .setSensitivity(sensitivity.coerceIn(0f, 1f))
            .setErrorCallback(onError)
            .build(context, onKeyword)
        Log.i(TAG, "initialised (sensitivity ${"%.2f".format(sensitivity.coerceIn(0f, 1f))})")
        PorcupineWake(manager, listener)
      } catch (e: PorcupineException) {
        Log.w(TAG, "init failed (${e.message ?: e.javaClass.simpleName}); using bundled detector")
        null
      }
    }
  }
}
