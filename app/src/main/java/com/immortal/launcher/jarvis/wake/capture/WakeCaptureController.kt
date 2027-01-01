/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Drives one *Teach Jarvis your voice* session: consent, then a few continuous prompts. On Record the
 * [WakeCaptureSession] starts immediately (no countdown) and records raw while the owner repeats the phrase; a live
 * elapsed timer ticks and the owner taps Done to end the take, which is written by [WakeCaptureStore]. The long clip
 * is auto-split into individual utterances off-device. It holds the immutable [WakeCaptureState] and publishes a
 * [CaptureUi] the screen observes. Main thread only (the session posts its results back to it). A retention sweep runs
 * on open and the quota is checked before every take, so the store's rules are enforced here, not trusted to the UI.
 *
 * Nothing is uploaded and nothing is logged beyond counts.
 */
internal class WakeCaptureController(
    private val store: WakeCaptureStore,
    private val facts: WakeCaptureFacts,
    private val clock: () -> Long = System::currentTimeMillis,
) {
  private val main = Handler(Looper.getMainLooper())
  private val session = WakeCaptureSession(SessionEvents())
  private var state = WakeCaptureState(WakeCapturePlan.prompts())
  private var elapsedSec = 0

  private val _ui = MutableStateFlow(uiFor(Phase.CONSENT))
  val ui: StateFlow<CaptureUi> = _ui.asStateFlow()

  init {
    store.sweepExpired(clock())
    publish(Phase.CONSENT)
  }

  /** The owner accepted the consent screen (asked every session, never remembered). */
  fun giveConsent() {
    state = state.withConsent()
    toReadyOrDone()
  }

  /** Begin the current prompt: recording starts at once (the owner repeats the phrase), capped at the quota. */
  fun recordCurrent() {
    val prompt = state.current ?: return
    if (!state.consentGiven) return
    if (!store.hasRoomFor(prompt.captureMs)) {
      publish(Phase.QUOTA_FULL)
      return
    }
    elapsedSec = 0
    publish(Phase.RECORDING)
    main.postDelayed(elapsedTick, SECOND_MS)
    session.start(prompt.captureMs)
  }

  /** The owner tapped Done: end the continuous take and keep what was recorded (the session delivers it). */
  fun finishTake() {
    session.finish()
  }

  /** Skip the current prompt without recording. */
  fun skipCurrent() {
    cancel()
    state = state.skip()
    toReadyOrDone()
  }

  /** Delete every recording. Returns how many clips were removed. */
  fun deleteAll(): Int {
    val removed = store.deleteAll()
    publish(_ui.value.phase)
    return removed
  }

  /** Stop any in-flight capture and its timer (leaving the screen, or a skip). */
  fun cancel() {
    main.removeCallbacks(elapsedTick)
    session.cancel()
  }

  /** The screen went off or the page left it: the take is thrown away, and the prompt can be recorded again. */
  fun interrupted() {
    if (_ui.value.phase != Phase.RECORDING) return
    cancel()
    toReadyOrDone()
  }

  /** Ticks the on-screen elapsed seconds while a continuous take records. */
  private val elapsedTick = object : Runnable {
    override fun run() {
      elapsedSec++
      publish(Phase.RECORDING)
      main.postDelayed(this, SECOND_MS)
    }
  }

  private fun writeTake(pcm: ByteArray) {
    val prompt = state.current ?: return
    val now = clock()
    val clip = "${prompt.id}-$now${WakeCaptureStore.WAV_EXT}"
    val written = store.writeTake(facts.entryFor(prompt, clip, now, pcm), pcm)
    if (written != null) state = state.accept(written)
    toReadyOrDone()
  }

  private fun toReadyOrDone() = publish(if (state.finished) Phase.DONE else Phase.READY)

  private fun publish(phase: Phase) {
    _ui.value = uiFor(phase)
  }

  private fun uiFor(phase: Phase) = CaptureUi(
      phase = phase,
      prompt = state.current,
      completed = state.completed,
      total = state.total,
      elapsedSec = elapsedSec,
      clipCount = store.clipCount(),
  )

  private inner class SessionEvents : WakeCaptureSession.Events {
    override fun onCaptured(pcm: ByteArray) {
      main.removeCallbacks(elapsedTick)
      writeTake(pcm)
    }

    override fun onFailed(reason: String) {
      main.removeCallbacks(elapsedTick)
      // Stay on the same prompt so the owner can try the take again.
      publish(Phase.READY)
    }
  }

  private companion object {
    const val SECOND_MS = 1_000L
  }
}

/** Where a session is right now, for the screen to render. */
internal enum class Phase { CONSENT, READY, RECORDING, QUOTA_FULL, DONE }

/** The immutable snapshot the screen renders from. */
internal data class CaptureUi(
    val phase: Phase,
    val prompt: WakeCapturePrompt?,
    val completed: Int,
    val total: Int,
    val elapsedSec: Int,
    val clipCount: Int,
)
