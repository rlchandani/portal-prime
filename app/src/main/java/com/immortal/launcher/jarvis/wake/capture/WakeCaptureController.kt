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
 * Drives one *Teach Jarvis your voice* session: consent, then the guided prompts, each counted down, recorded raw by
 * [WakeCaptureSession], reviewed (keep or redo), and on keep written by [WakeCaptureStore]. It holds the immutable
 * [WakeCaptureState] and publishes a [CaptureUi] the screen observes. Main thread only (the session posts its results
 * back to it). A retention sweep runs on open and the quota is checked before every take, so the store's rules are
 * enforced here rather than trusted to the UI.
 *
 * A take is only written to disk when the owner keeps it, so a redo leaves nothing behind. Nothing is uploaded and
 * nothing is logged beyond counts.
 */
internal class WakeCaptureController(
    private val store: WakeCaptureStore,
    private val facts: WakeCaptureFacts,
    private val clock: () -> Long = System::currentTimeMillis,
) {
  private val main = Handler(Looper.getMainLooper())
  private val session = WakeCaptureSession(SessionEvents())
  private var state = WakeCaptureState(WakeCapturePlan.prompts())
  private var pendingPcm: ByteArray? = null
  private var countdownLeft = 0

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

  /** Begin the current prompt: a short countdown, then recording. Stops at the quota. */
  fun recordCurrent() {
    val prompt = state.current ?: return
    if (!state.consentGiven) return
    if (!store.hasRoomFor(prompt.captureMs)) {
      publish(Phase.QUOTA_FULL)
      return
    }
    countdownLeft = COUNTDOWN_SECONDS
    publish(Phase.COUNTDOWN)
    main.postDelayed(tick, SECOND_MS)
  }

  /** Keep the take under review: write it (WAV + sidecar) and move on. */
  fun keepTake() {
    val prompt = state.current ?: return
    val pcm = pendingPcm ?: return
    val now = clock()
    val clip = "${prompt.id}-$now${WakeCaptureStore.WAV_EXT}"
    val written = store.writeTake(facts.entryFor(prompt, clip, now, pcm), pcm)
    pendingPcm = null
    if (written != null) state = state.accept(written)
    toReadyOrDone()
  }

  /** Discard the take under review and return to the same prompt. */
  fun redoTake() {
    pendingPcm = null
    toReadyOrDone()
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

  /** Stop any in-flight countdown or capture (leaving the screen, or a redo). */
  fun cancel() {
    main.removeCallbacks(tick)
    session.cancel()
    pendingPcm = null
  }

  private val tick = object : Runnable {
    override fun run() {
      countdownLeft--
      if (countdownLeft <= 0) beginCapture() else { publish(Phase.COUNTDOWN); main.postDelayed(this, SECOND_MS) }
    }
  }

  private fun beginCapture() {
    val prompt = state.current ?: return
    publish(Phase.RECORDING)
    session.start(prompt.captureMs)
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
      countdown = countdownLeft,
      clipCount = store.clipCount(),
  )

  private inner class SessionEvents : WakeCaptureSession.Events {
    override fun onCaptured(pcm: ByteArray) {
      pendingPcm = pcm
      publish(Phase.REVIEW)
    }

    override fun onFailed(reason: String) {
      pendingPcm = null
      // Stay on the same prompt so the owner can try the take again.
      publish(Phase.READY)
    }
  }

  private companion object {
    const val COUNTDOWN_SECONDS = 3
    const val SECOND_MS = 1_000L
  }
}

/** Where a session is right now, for the screen to render. */
internal enum class Phase { CONSENT, READY, COUNTDOWN, RECORDING, REVIEW, QUOTA_FULL, DONE }

/** The immutable snapshot the screen renders from. */
internal data class CaptureUi(
    val phase: Phase,
    val prompt: WakeCapturePrompt?,
    val completed: Int,
    val total: Int,
    val countdown: Int,
    val clipCount: Int,
)
